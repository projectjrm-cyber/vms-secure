package com.vms.controller;

import com.vms.service.OfficeVisitorAccess;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@Profile("centralized")
public class OfficeContextController {
    private final OfficeVisitorAccess offices;
    private final JdbcClient jdbc;
    private final com.vms.service.VisitHandoverService decisions;

    private final String referenceRoot;

    public OfficeContextController(OfficeVisitorAccess offices, JdbcClient jdbc, com.vms.service.VisitHandoverService decisions,
            @org.springframework.beans.factory.annotation.Value("${vms.release.reference-root:}") String referenceRoot) {
        this.offices = offices;
        this.jdbc = jdbc;
        this.decisions = decisions;
        this.referenceRoot = referenceRoot;
    }

    @GetMapping("/api/offices/operational")
    public List<OfficeVisitorAccess.Scope> operational(HttpServletRequest request) {
        return offices.operationalOffices(request);
    }

    @GetMapping("/api/offices/current")
    public OfficeContext current(HttpServletRequest request) {
        var scope = offices.requireScope(request);
        return new OfficeContext(scope, offices.stations(scope), decisions.mayDecide(request, scope));
    }

    @GetMapping("/api/offices/banner")
    public BannerProfile banner(HttpServletRequest request) {
        var session = request.getSession(false);
        if ("SUPER_ADMIN".equals(session.getAttribute(AuthController.STAFF_ROLE_SESSION_ATTRIBUTE))) {
            return jdbc.sql("""
                    SELECT f.id AS officer_id, f.name AS officer_name, d.name AS designation, f.service_category,
                           o.name AS office_name, u.division, f.portrait_data IS NOT NULL AS portrait_available
                    FROM offices o JOIN organizational_units u ON u.id = o.unit_id AND u.active
                    JOIN officer_tenures t ON t.office_id = o.id AND t.ends_on IS NULL
                    JOIN officers f ON f.id = t.officer_id AND f.active
                    JOIN officer_designations d ON d.id = t.designation_id
                    WHERE o.code = :code AND o.active AND u.division_root
                      AND t.starts_on <= CAST(now() AT TIME ZONE 'Asia/Kolkata' AS date)
                    """).param("code", referenceRoot).query(BannerProfile.class).optional()
                    .orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND));
        }
        var scope = offices.requireScope(request);
        return new BannerProfile(scope.officerId(), scope.officerName(), scope.designation(), scope.serviceCategory(),
                scope.officeName(), scope.division(), scope.portraitAvailable());
    }

    @GetMapping("/api/offices/banner/portrait")
    public ResponseEntity<byte[]> bannerPortrait(HttpServletRequest request) {
        return portraitFor(banner(request).officerId());
    }

    @GetMapping("/api/offices/current/portrait")
    public ResponseEntity<byte[]> portrait(HttpServletRequest request) {
        return portraitFor(offices.requireScope(request).officerId());
    }

    private ResponseEntity<byte[]> portraitFor(Long officerId) {
        return jdbc.sql("""
                SELECT portrait_data, portrait_content_type FROM officers WHERE id = :id AND portrait_data IS NOT NULL
                """).param("id", officerId).query((rs, row) -> ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .contentType(MediaType.parseMediaType(rs.getString(2)))
                .body(rs.getBytes(1))).optional().orElseGet(() -> ResponseEntity.notFound().build());
    }

    public record BannerProfile(Long officerId, String officerName, String designation, String serviceCategory,
                                String officeName, String division, boolean portraitAvailable) {}

    public record OfficeContext(OfficeVisitorAccess.Scope scope, List<OfficeVisitorAccess.Station> stations, boolean mayDecide) {}
}

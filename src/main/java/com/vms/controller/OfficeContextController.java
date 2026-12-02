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

    public OfficeContextController(OfficeVisitorAccess offices, JdbcClient jdbc) {
        this.offices = offices;
        this.jdbc = jdbc;
    }

    @GetMapping("/api/offices/current")
    public OfficeContext current(HttpServletRequest request) {
        var scope = offices.requireScope(request);
        return new OfficeContext(scope, offices.stations(scope));
    }

    @GetMapping("/api/offices/current/portrait")
    public ResponseEntity<byte[]> portrait(HttpServletRequest request) {
        var scope = offices.requireScope(request);
        return jdbc.sql("""
                SELECT portrait_data, portrait_content_type FROM officers WHERE id = :id AND portrait_data IS NOT NULL
                """).param("id", scope.officerId()).query((rs, row) -> ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .contentType(MediaType.parseMediaType(rs.getString(2)))
                .body(rs.getBytes(1))).optional().orElseGet(() -> ResponseEntity.notFound().build());
    }

    public record OfficeContext(OfficeVisitorAccess.Scope scope, List<OfficeVisitorAccess.Station> stations) {}
}

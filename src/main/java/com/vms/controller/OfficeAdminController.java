package com.vms.controller;

import com.vms.config.SessionAccessInterceptor;
import com.vms.service.TenureTransferService;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;

@RestController
@Profile("migration")
@RequestMapping("/api/admin/offices")
public class OfficeAdminController {

    private final JdbcClient jdbc;
    private final TenureTransferService tenures;

    public OfficeAdminController(JdbcClient jdbc, TenureTransferService tenures) {
        this.jdbc = jdbc;
        this.tenures = tenures;
    }

    @GetMapping
    public List<Office> list() {
        return jdbc.sql("SELECT id, code, name, office_type, active FROM offices ORDER BY name, id")
                .query(Office.class).list();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Office create(@RequestBody CreateOffice request,
                         @SessionAttribute(SessionAccessInterceptor.USER_ID) Long actorId) {
        String code = requiredText(request.code(), 60, "Office code").toUpperCase(Locale.ROOT);
        String name = requiredText(request.name(), 150, "Office name");
        String officeType = requiredText(request.officeType(), 40, "Office type").toUpperCase(Locale.ROOT);
        if (!code.matches("[A-Z0-9_-]+") || !List.of("COMMISSIONER", "DCP", "OTHER").contains(officeType)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid office code or type");
        }
        try {
            Office office = jdbc.sql("""
                    INSERT INTO offices (code, name, office_type) VALUES (:code, :name, :type)
                    RETURNING id, code, name, office_type, active
                    """).param("code", code).param("name", name).param("type", officeType)
                    .query(Office.class).single();
            audit(actorId, office.id(), "OFFICE_CREATED");
            return office;
        } catch (DataIntegrityViolationException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "The office code or Commissioner office already exists");
        }
    }

    @PutMapping("/{id}")
    @Transactional
    public Office update(@PathVariable Long id, @RequestBody UpdateOffice request,
                         @SessionAttribute(SessionAccessInterceptor.USER_ID) Long actorId) {
        String name = requiredText(request.name(), 150, "Office name");
        if (request.active() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Office status is required");
        }

        jdbc.sql("SELECT id FROM offices WHERE id = :id FOR UPDATE").param("id", id)
                .query(Long.class).optional().orElseThrow(() ->
                        new ResponseStatusException(HttpStatus.NOT_FOUND, "Office not found"));
        if (!request.active() && jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM officer_tenures WHERE office_id = :id AND ends_on IS NULL)
                """).param("id", id).query(Boolean.class).single()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Close the current tenure before deactivating this office");
        }

        Office office = jdbc.sql("""
                UPDATE offices SET name = :name, active = :active WHERE id = :id
                RETURNING id, code, name, office_type, active
                """).param("id", id).param("name", name).param("active", request.active())
                .query(Office.class).single();
        audit(actorId, id, "OFFICE_UPDATED");
        return office;
    }

    @GetMapping("/{id}/tenures")
    public List<TenureTransferService.Tenure> tenureHistory(@PathVariable Long id) {
        return tenures.history(id);
    }

    @GetMapping("/replacement-candidates")
    public List<TenureTransferService.Candidate> replacementCandidates() {
        return tenures.replacementCandidates();
    }

    @PutMapping("/officers/{officerId}/status")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void updateOfficerStatus(@PathVariable Long officerId, @RequestBody OfficerStatus request,
                                    @SessionAttribute(SessionAccessInterceptor.USER_ID) Long actorId) {
        tenures.setOfficerActive(officerId, actorId, request.active());
    }

    @PostMapping("/{id}/transfer")
    public TenureTransferService.TransferResult transfer(
            @PathVariable Long id, @RequestBody TenureTransferService.Transfer request,
            @SessionAttribute(SessionAccessInterceptor.USER_ID) Long actorId) {
        return tenures.transfer(id, actorId, request);
    }

    @PutMapping("/{id}/users/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void assignUser(@PathVariable Long id, @PathVariable Long userId, @RequestBody OfficeUser request,
                           @SessionAttribute(SessionAccessInterceptor.USER_ID) Long actorId) {
        lockActiveOffice(id);
        if (request.officerId() != null && !jdbc.sql("""
                SELECT EXISTS(SELECT 1 FROM officer_tenures WHERE office_id = :office
                              AND officer_id = :officer AND ends_on IS NULL)
                """).param("office", id).param("officer", request.officerId()).query(Boolean.class).single()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Select the current incumbent for an officer account");
        }
        int changed = jdbc.sql("""
                UPDATE users SET office_id = :office, officer_id = :officer
                WHERE id = :user AND role <> 'SUPER_ADMIN'
                """).param("office", id).param("officer", request.officerId(), java.sql.Types.BIGINT)
                .param("user", userId).update();
        if (changed != 1) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Office user not found");
        }
        auditRecord(actorId, id, "OFFICE_USER_ASSIGNED", "USER", userId);
    }

    @PostMapping("/{id}/incumbent")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Long assignInitialIncumbent(@PathVariable Long id, @RequestBody InitialIncumbent request,
                                       @SessionAttribute(SessionAccessInterceptor.USER_ID) Long actorId) {
        lockActiveOffice(id);
        if (request.officerId() == null || request.startsOn() == null
                || request.startsOn().isAfter(LocalDate.now(com.vms.service.DailyVisitorCheckout.ZONE_ID))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Provide an officer and a valid tenure start date");
        }
        String designation = requiredText(request.designationCode(), 60, "Designation").toUpperCase(Locale.ROOT);
        try {
            Long tenureId = jdbc.sql("""
                    INSERT INTO officer_tenures(office_id, officer_id, designation_id, starts_on, officer_name_snapshot)
                    SELECT :office, f.id, d.id, :startsOn, f.name FROM officers f CROSS JOIN officer_designations d
                    JOIN offices o ON o.id = :office
                    WHERE f.id = :officer AND f.active AND d.code = :designation AND d.code = o.office_type
                      AND NOT EXISTS (SELECT 1 FROM officer_tenures WHERE office_id = :office)
                    RETURNING id
                    """).param("office", id).param("officer", request.officerId()).param("designation", designation)
                    .param("startsOn", request.startsOn()).query(Long.class).optional()
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT,
                            "An initial incumbent requires an active officer, matching designation, and an office without tenures"));
            jdbc.sql("""
                    UPDATE officers SET designation_id = (SELECT designation_id FROM officer_tenures WHERE id = :tenure),
                        service_category = :category WHERE id = :officer
                    """).param("tenure", tenureId).param("officer", request.officerId())
                    .param("category", request.serviceCategory() == null ? null
                            : requiredText(request.serviceCategory(), 60, "Service category"), java.sql.Types.VARCHAR).update();
            auditRecord(actorId, id, "INCUMBENT_ASSIGNED", "TENURE", tenureId);
            return tenureId;
        } catch (DataIntegrityViolationException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "The officer already has a current tenure");
        }
    }

    @PostMapping("/{id}/stations")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Long addStation(@PathVariable Long id, @RequestBody StationRequest request,
                           @SessionAttribute(SessionAccessInterceptor.USER_ID) Long actorId) {
        lockActiveOffice(id);
        String code = requiredText(request.code(), 60, "Station code").toUpperCase(Locale.ROOT);
        String name = requiredText(request.name(), 150, "Station name");
        Long station = jdbc.sql("""
                INSERT INTO police_stations (code, name, name_kn) VALUES (:code, :name, :nameKn)
                ON CONFLICT (code) DO UPDATE SET code = EXCLUDED.code
                WHERE police_stations.name = EXCLUDED.name AND police_stations.active
                RETURNING id
                """).param("code", code).param("name", name).param("nameKn",
                        request.nameKn() == null ? null : requiredText(request.nameKn(), 150, "Kannada name"),
                        java.sql.Types.VARCHAR).query(Long.class).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Station code belongs to a different or inactive station"));
        int changed = jdbc.sql("""
                INSERT INTO office_police_stations (office_id, police_station_id) VALUES (:office, :station)
                ON CONFLICT DO NOTHING
                """).param("office", id).param("station", station).update();
        if (changed == 1) {
            auditRecord(actorId, id, "OFFICE_STATION_ASSIGNED", "POLICE_STATION", station);
        }
        return station;
    }

    @PutMapping(value = "/{id}/incumbent/portrait", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void updatePortrait(@PathVariable Long id, @RequestParam MultipartFile photo,
                               @SessionAttribute(SessionAccessInterceptor.USER_ID) Long actorId) throws IOException {
        lockActiveOffice(id);
        if (photo.isEmpty() || photo.getSize() > 2 * 1024 * 1024) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Provide a JPEG or PNG portrait under 2 MB");
        }
        byte[] contents = photo.getBytes();
        String type;
        if (contents.length >= 8 && contents[0] == (byte) 0x89 && contents[1] == 'P'
                && contents[2] == 'N' && contents[3] == 'G') {
            type = MediaType.IMAGE_PNG_VALUE;
        } else if (contents.length >= 3 && contents[0] == (byte) 0xff && contents[1] == (byte) 0xd8
                && contents[2] == (byte) 0xff) {
            type = MediaType.IMAGE_JPEG_VALUE;
        } else {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Provide a valid JPEG or PNG portrait");
        }
        Long officerId = jdbc.sql("""
                UPDATE officers SET portrait_data = :photo, portrait_content_type = :type
                WHERE id = (SELECT officer_id FROM officer_tenures WHERE office_id = :office AND ends_on IS NULL)
                RETURNING id
                """).param("photo", contents).param("type", type).param("office", id)
                .query(Long.class).optional().orElseThrow(() ->
                        new ResponseStatusException(HttpStatus.NOT_FOUND, "Office has no current incumbent"));
        auditRecord(actorId, id, "OFFICER_PORTRAIT_UPDATED", "OFFICER", officerId);
    }

    private void lockActiveOffice(Long id) {
        jdbc.sql("SELECT id FROM offices WHERE id = :id AND active FOR UPDATE").param("id", id)
                .query(Long.class).optional().orElseThrow(() ->
                        new ResponseStatusException(HttpStatus.NOT_FOUND, "Active office not found"));
    }

    private void audit(Long actorId, Long officeId, String action) {
        auditRecord(actorId, officeId, action, "OFFICE", officeId);
    }

    private void auditRecord(Long actorId, Long officeId, String action, String type, Long recordId) {
        jdbc.sql("""
                INSERT INTO audit_events (actor_user_id, actor_type, action, office_id, record_type, record_id)
                VALUES (:actorId, 'USER', :action, :officeId, :type, :recordId)
                """).param("actorId", actorId).param("officeId", officeId).param("action", action).param("type", type).param("recordId", recordId).update();
    }

    private String requiredText(String value, int maxLength, String label) {
        if (value == null || value.isBlank() || value.strip().length() > maxLength) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, label + " is required or has an invalid length");
        }
        return value.strip();
    }

    public record OfficerStatus(Boolean active) {}
    public record OfficeUser(Long officerId) {}
    public record InitialIncumbent(Long officerId, String designationCode, LocalDate startsOn, String serviceCategory) {}
    public record StationRequest(String code, String name, String nameKn) {}
    public record Office(Long id, String code, String name, String officeType, boolean active) {}
    public record CreateOffice(String code, String name, String officeType) {}
    public record UpdateOffice(String name, Boolean active) {}
}

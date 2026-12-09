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
    private final com.vms.service.OfficeSignupService officeSignup;

    public OfficeAdminController(JdbcClient jdbc, TenureTransferService tenures, com.vms.service.OfficeSignupService officeSignup) {
        this.jdbc = jdbc;
        this.tenures = tenures;
        this.officeSignup = officeSignup;
    }

    @GetMapping
    public List<Office> list() {
        return jdbc.sql("SELECT id, code, name, office_type, active, unit_id FROM offices ORDER BY name, id")
                .query(Office.class).list();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Office create(@RequestBody CreateOffice request,
                         @SessionAttribute(SessionAccessInterceptor.USER_ID) Long actorId) {
        String code = requiredText(request.code(), 60, "Office code").toUpperCase(Locale.ROOT);
        String name = requiredText(request.name(), 150, "Office name");
        String officeType = request.officeType() == null ? "OTHER" : requiredText(request.officeType(), 40, "Office type").toUpperCase(Locale.ROOT);
        if (!code.matches("[A-Z0-9_-]+") || !List.of("COMMISSIONER", "DCP", "OTHER").contains(officeType)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid office code or type");
        }
        try {
            Long unit = request.unitId();
            if (unit == null) {
                unit = jdbc.sql("""
                        INSERT INTO organizational_units(name, parent_id, department, division)
                        VALUES (:name, :parent, :department, :division) RETURNING id
                        """).param("name", name).param("parent", request.parentId(), java.sql.Types.BIGINT)
                        .param("department", request.department(), java.sql.Types.VARCHAR)
                        .param("division", request.division(), java.sql.Types.VARCHAR).query(Long.class).single();
            }
            Office office = jdbc.sql("""
                    INSERT INTO offices (code, name, office_type, unit_id) VALUES (:code, :name, :type, :unit)
                    RETURNING id, code, name, office_type, active, unit_id
                    """).param("code", code).param("name", name).param("type", officeType).param("unit", unit)
                    .query(Office.class).single();
            audit(actorId, office.id(), "OFFICE_CREATED");
            return office;
        } catch (DataIntegrityViolationException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "The office code already exists or the organizational unit is invalid");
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

        Office office = jdbc.sql("""
                UPDATE offices SET name = :name, active = :active, unit_id = coalesce(:unit, unit_id) WHERE id = :id
                RETURNING id, code, name, office_type, active, unit_id
                """).param("id", id).param("name", name).param("active", request.active())
                .param("unit", request.unitId(), java.sql.Types.BIGINT)
                .query(Office.class).single();
        audit(actorId, id, "OFFICE_UPDATED");
        return office;
    }

    @PutMapping("/{id}/signup-code")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void setSignupCode(@PathVariable Long id, @RequestBody SignupCode input) {
        officeSignup.setCode(id, input.code());
    }

    public record SignupCode(String code) {}

    @GetMapping("/{id}/stations")
    public List<StationRequest> assignedStations(@PathVariable Long id) {
        return jdbc.sql("""
                SELECT s.code, s.name, s.name_kn FROM police_stations s
                JOIN office_police_stations m ON m.police_station_id = s.id WHERE m.office_id = :id ORDER BY s.name
                """).param("id", id).query(StationRequest.class).list();
    }

    @DeleteMapping("/{id}/stations/{code}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void unassignStation(@PathVariable Long id, @PathVariable String code,
                                @SessionAttribute(SessionAccessInterceptor.USER_ID) Long actorId) {
        lockActiveOffice(id);
        jdbc.sql("""
                DELETE FROM office_police_stations WHERE office_id = :office
                AND police_station_id = (SELECT id FROM police_stations WHERE code = :code)
                """).param("office", id).param("code", code).update();
        audit(actorId, id, "OFFICE_STATION_UNASSIGNED");
    }

    @GetMapping("/{id}/tenures")
    public List<TenureTransferService.Tenure> tenureHistory(@PathVariable Long id) {
        return tenures.history(id);
    }

    @PutMapping("/{id}/tenures/{tenureId}/close")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void closeTenure(@PathVariable Long id, @PathVariable Long tenureId,
                            @SessionAttribute(SessionAccessInterceptor.USER_ID) Long actor) {
        lockActiveOffice(id);
        boolean hasOpenVisits = jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM visitors v WHERE v.office_id = :office
                    AND v.check_out_time IS NULL AND v.status IN ('PENDING', 'APPROVED')
                    AND (v.officer_tenure_id = :tenure OR EXISTS (
                        SELECT 1 FROM visit_handovers h WHERE h.visit_id = v.id AND h.closed_at IS NULL
                            AND h.successor_tenure_id = :tenure)))
                """).param("office", id).param("tenure", tenureId).query(Boolean.class).single();
        if (hasOpenVisits) throw new ResponseStatusException(HttpStatus.CONFLICT, "Replace the incumbent to hand over open visits");
        int count = jdbc.sql("""
                UPDATE officer_tenures SET ends_on = CAST(now() AT TIME ZONE 'Asia/Kolkata' AS date), closed_at = now()
                WHERE id = :tenure AND office_id = :office AND ends_on IS NULL
                """).param("office", id).param("tenure", tenureId).update();
        if (count == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Active tenure not found");
        jdbc.sql("""
                UPDATE office_memberships SET ends_on = greatest(starts_on, CAST(now() AT TIME ZONE 'Asia/Kolkata' AS date))
                WHERE officer_tenure_id = :tenure AND ends_on IS NULL
                """).param("tenure", tenureId).update();
        jdbc.sql("""
                DELETE FROM organizational_permissions p WHERE p.office_id = :office AND p.user_id IN (
                    SELECT user_id FROM office_memberships WHERE officer_tenure_id = :tenure)
                """).param("office", id).param("tenure", tenureId).update();
        auditRecord(actor, id, "TENURE_CLOSED", "TENURE", tenureId);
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

    @PostMapping(value = "/{id}/transfer/new-officer", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Transactional(rollbackFor = IOException.class)
    public TenureTransferService.TransferResult transferToNewOfficer(
            @PathVariable Long id, @RequestPart("officer") IncomingOfficer input,
            @RequestPart(name = "photo", required = false) MultipartFile photo,
            @SessionAttribute(SessionAccessInterceptor.USER_ID) Long actor) throws IOException {
        lockActiveOffice(id);
        String name = requiredText(input.name(), 255, "Officer name");
        String mobile = input.mobile() == null ? "" : input.mobile().strip();
        if (!mobile.isEmpty() && !mobile.matches("[+]?[0-9]{8,15}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a valid mobile number");
        }
        String phone = optionalText(input.officePhone(), 40, "Office telephone");
        String service = optionalText(input.serviceCategory(), 60, "Service suffix");
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(lower(:name), 637260))")
                .param("name", name).query((rs, row) -> true).single();
        if (jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM officers WHERE lower(name) = lower(:name) AND mobile_number = :mobile)
                """).param("name", name).param("mobile", mobile).query(Boolean.class).single()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "An officer with this name and mobile already exists");
        }
        Long officerId = jdbc.sql("""
                INSERT INTO officers(name, mobile_number, office_phone, service_category, department, division, has_pa)
                SELECT :name, :mobile, :phone, :service, u.department, u.division, false
                FROM offices o LEFT JOIN organizational_units u ON u.id = o.unit_id WHERE o.id = :office
                RETURNING id
                """).param("name", name).param("mobile", mobile).param("phone", phone, java.sql.Types.VARCHAR)
                .param("service", service, java.sql.Types.VARCHAR).param("office", id).query(Long.class).single();
        if (photo != null && !photo.isEmpty()) savePortrait(officerId, photo);
        return tenures.transfer(id, actor, new TenureTransferService.Transfer(input.expectedTenureId(), officerId));
    }

    private String optionalText(String value, int maxLength, String label) {
        return value == null || value.isBlank() ? null : requiredText(value, maxLength, label);
    }

    public record IncomingOfficer(Long expectedTenureId, String name, String mobile, String officePhone, String serviceCategory) {}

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
        jdbc.sql("""
                UPDATE office_memberships SET ends_on = greatest(starts_on, CAST(now() AT TIME ZONE 'Asia/Kolkata' AS date))
                WHERE user_id = :user AND office_id = :office AND ends_on IS NULL
                """).param("user", userId).param("office", id).update();
        jdbc.sql("""
                INSERT INTO office_memberships(user_id, office_id, officer_tenure_id, starts_on, ends_on)
                VALUES (:user, :office, (SELECT id FROM officer_tenures WHERE office_id = :office
                    AND officer_id = :officer AND ends_on IS NULL),
                    coalesce(:starts, CAST(now() AT TIME ZONE 'Asia/Kolkata' AS date)), :ends)
                """).param("user", userId).param("office", id).param("officer", request.officerId(), java.sql.Types.BIGINT)
                .param("starts", request.startsOn(), java.sql.Types.DATE).param("ends", request.endsOn(), java.sql.Types.DATE).update();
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
                    INSERT INTO officer_tenures(office_id, officer_id, designation_id, starts_on, officer_name_snapshot, assignment_type)
                    SELECT :office, f.id, d.id, :startsOn, f.name, :assignment FROM officers f CROSS JOIN officer_designations d
                    JOIN offices o ON o.id = :office
                    WHERE f.id = :officer AND f.active AND d.code = :designation
                      AND NOT EXISTS (SELECT 1 FROM officer_tenures WHERE office_id = :office
                          AND (ends_on IS NULL OR ends_on > :startsOn))
                    RETURNING id
                    """).param("office", id).param("officer", request.officerId()).param("designation", designation)
                    .param("startsOn", request.startsOn()).param("assignment", request.assignmentType() == null ? "PRIMARY" : request.assignmentType())
                    .query(Long.class).optional()
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT,
                            "An initial incumbent requires an active officer, matching designation, and an office without tenures"));
            jdbc.sql("""
                    UPDATE officers SET designation_id = coalesce(designation_id, (SELECT designation_id FROM officer_tenures WHERE id = :tenure)),
                        service_category = coalesce(:category, service_category) WHERE id = :officer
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

    @GetMapping("/{id}/notification")
    public NotificationSettings notification(@PathVariable Long id) {
        return jdbc.sql("""
                SELECT recipient, template_sid, verified, enabled FROM office_notifications WHERE office_id = :id
                """).param("id", id).query(NotificationSettings.class).optional()
                .orElseGet(() -> new NotificationSettings(null, null, false, false));
    }

    @PutMapping("/{id}/notification")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void configureNotification(@PathVariable Long id, @RequestBody NotificationSettings input,
                                      @SessionAttribute(SessionAccessInterceptor.USER_ID) Long actor) {
        lockActiveOffice(id);
        String template = input.templateSid() == null ? "" : input.templateSid().trim();
        boolean authorized = input.enabled() == null ? input.verified() : input.enabled();
        if (input.recipient() == null || !input.recipient().matches("[+][1-9][0-9]{7,14}")
                || (!template.isEmpty() && !template.matches("HX[0-9a-fA-F]{32}"))
                || (authorized && !input.verified())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Provide a valid recipient and optional Twilio template SID");
        }
        int changed = jdbc.sql("""
                INSERT INTO office_notifications(office_id, officer_tenure_id, recipient, template_sid, verified, enabled)
                SELECT :id, id, :recipient, :template, :verified, :enabled FROM officer_tenures
                WHERE office_id = :id AND ends_on IS NULL
                ON CONFLICT (office_id) DO UPDATE SET officer_tenure_id = EXCLUDED.officer_tenure_id,
                    recipient = EXCLUDED.recipient, template_sid = EXCLUDED.template_sid,
                    verified = EXCLUDED.verified, enabled = EXCLUDED.enabled
                """).param("id", id).param("recipient", input.recipient()).param("template", template)
                .param("verified", input.verified()).param("enabled", authorized).update();
        if (changed == 0) throw new ResponseStatusException(HttpStatus.CONFLICT, "Assign an incumbent first");
        audit(actor, id, "OFFICE_NOTIFICATION_UPDATED");
    }

    public record NotificationSettings(String recipient, String templateSid, boolean verified, Boolean enabled) {}

    @PutMapping(value = "/{id}/incumbent/portrait", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void updatePortrait(@PathVariable Long id, @RequestParam MultipartFile photo,
                               @SessionAttribute(SessionAccessInterceptor.USER_ID) Long actorId) throws IOException {
        lockActiveOffice(id);
        Long officer = jdbc.sql("SELECT officer_id FROM officer_tenures WHERE office_id = :id AND ends_on IS NULL")
                .param("id", id).query(Long.class).optional().orElseThrow(() ->
                        new ResponseStatusException(HttpStatus.NOT_FOUND, "Office has no current incumbent"));
        savePortrait(officer, photo);
        auditRecord(actorId, id, "OFFICER_PORTRAIT_UPDATED", "OFFICER", officer);
    }

    @PutMapping(value = "/officers/{officerId}/portrait", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void updateOfficerPortrait(@PathVariable Long officerId, @RequestParam MultipartFile photo) throws IOException {
        savePortrait(officerId, photo);
    }

    private void savePortrait(Long officerId, MultipartFile photo) throws IOException {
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
        int updated = jdbc.sql("""
                UPDATE officers SET portrait_data = :photo, portrait_content_type = :type WHERE id = :id
                """).param("photo", contents).param("type", type).param("id", officerId).update();
        if (updated == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Officer not found");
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
    public record OfficeUser(Long officerId, LocalDate startsOn, LocalDate endsOn) {}
    public record InitialIncumbent(Long officerId, String designationCode, LocalDate startsOn, String serviceCategory, String assignmentType) {}
    public record StationRequest(String code, String name, String nameKn) {}
    public record Office(Long id, String code, String name, String officeType, boolean active, Long unitId) {}
    public record CreateOffice(String code, String name, String officeType, Long unitId, Long parentId,
                               String department, String division) {}
    public record UpdateOffice(String name, Boolean active, Long unitId) {}
}

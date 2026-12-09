package com.vms.service;

import com.vms.config.SessionAccessInterceptor;
import com.vms.entity.Visitor;
import com.vms.repository.VisitorRepository;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.persistence.EntityManager;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

@Service
public class OfficeVisitorAccess {
    private final JdbcClient jdbc;
    private final VisitorRepository visits;
    private final boolean enabled;
    private final EntityManager entityManager;

    public OfficeVisitorAccess(JdbcClient jdbc, VisitorRepository visits,
                               @Value("${vms.centralized.enabled:false}") boolean enabled, Environment environment, EntityManager entityManager) {
        if (enabled && !environment.matchesProfiles("migration")) {
            throw new IllegalStateException("The centralized profile requires the migration profile.");
        }
        this.jdbc = jdbc;
        this.visits = visits;
        this.enabled = enabled;
        this.entityManager = entityManager;
    }

    public boolean enabled() {
        return enabled;
    }

    public Scope requireScope(HttpServletRequest request) {
        var session = request.getSession(false);
        Object userId = session == null ? null : session.getAttribute(SessionAccessInterceptor.USER_ID);
        if (userId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        List<Scope> available = operationalOffices(request);
        String selected = request.getHeader("X-VMS-Office");
        if (selected == null) selected = request.getParameter("operatingOffice");
        if (selected == null && available.size() > 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Select an operating office");
        }
        final String office = selected;
        return available.stream().filter(scope -> office == null || scope.officeId().toString().equals(office))
                .findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN, "No active office assignment"));
    }

    public List<Scope> operationalOffices(HttpServletRequest request) {
        var session = request.getSession(false);
        Object userId = session == null ? null : session.getAttribute(SessionAccessInterceptor.USER_ID);
        if (userId == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        return jdbc.sql("""
                SELECT DISTINCT o.id AS office_id, o.name AS office_name, t.id AS tenure_id, f.id AS officer_id,
                       f.name AS officer_name, d.name AS designation, f.service_category,
                       f.portrait_data IS NOT NULL AS portrait_available, o.unit_id, ou.division,
                       coalesce(parent_office.name, parent.name) AS reporting_authority
                FROM users u
                JOIN office_memberships m ON m.user_id = u.id
                JOIN offices o ON o.id = m.office_id AND o.active
                LEFT JOIN organizational_units ou ON ou.id = o.unit_id
                LEFT JOIN organizational_units parent ON parent.id = ou.parent_id
                LEFT JOIN LATERAL (
                    SELECT name FROM offices WHERE unit_id = parent.id AND active ORDER BY id LIMIT 1
                ) parent_office ON true
                JOIN officer_tenures t ON t.office_id = o.id AND t.ends_on IS NULL AND t.starts_on <= CAST(now() AT TIME ZONE 'Asia/Kolkata' AS date)
                JOIN officers f ON f.id = t.officer_id AND f.active
                JOIN officer_designations d ON d.id = t.designation_id
                WHERE u.id = :userId AND u.active
                  AND (ou.id IS NULL OR ou.active)
                  AND m.starts_on <= CAST(now() AT TIME ZONE 'Asia/Kolkata' AS date)
                  AND (m.ends_on IS NULL OR m.ends_on > CAST(now() AT TIME ZONE 'Asia/Kolkata' AS date))
                  AND (m.officer_tenure_id IS NULL OR m.officer_tenure_id = t.id)
                ORDER BY o.name, o.id
                """).param("userId", userId).query(Scope.class).list();
    }

    public List<Station> stations(Scope scope) {
        return jdbc.sql("""
                SELECT p.id, p.name, p.name_kn
                FROM office_police_stations m JOIN police_stations p ON p.id = m.police_station_id
                WHERE m.office_id = :office AND p.active ORDER BY p.name, p.id
                """).param("office", scope.officeId()).query(Station.class).list();
    }

    public Optional<NotificationRoute> notificationRoute(Long visitId) {
        return jdbc.sql("""
                SELECT n.recipient, n.template_sid
                FROM visitors v JOIN office_notifications n
                  ON n.office_id = v.office_id AND n.officer_tenure_id = v.officer_tenure_id
                JOIN offices o ON o.id = n.office_id AND o.active
                LEFT JOIN organizational_units unit ON unit.id = o.unit_id
                JOIN officer_tenures t ON t.id = n.officer_tenure_id AND t.ends_on IS NULL
                JOIN officers f ON f.id = t.officer_id AND f.active
                WHERE v.id = :visit AND n.enabled AND n.verified AND (unit.id IS NULL OR unit.active)
                """).param("visit", visitId).query(NotificationRoute.class).optional();
    }

    public void recordNotification(Long visitId, String sid, String recipient) {
        jdbc.sql("""
                UPDATE visitors SET whatsapp_message_sid = :sid, notification_recipient = :recipient WHERE id = :visit
                """).param("sid", sid).param("recipient", recipient).param("visit", visitId).update();
    }

    public boolean isNotificationRecipient(Long visitId, String recipient) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM visitors WHERE id = :id AND notification_recipient = :recipient)")
                .param("id", visitId).param("recipient", recipient).query(Boolean.class).single();
    }

    public record NotificationRoute(String recipient, String templateSid) {}

    public Optional<Long> currentNotificationOfficer(Long visitId) {
        return jdbc.sql("""
                SELECT v.officer_id FROM visitors v
                JOIN offices o ON o.id = v.office_id AND o.active
                JOIN officer_tenures t ON t.id = v.officer_tenure_id AND t.ends_on IS NULL
                JOIN officers f ON f.id = v.officer_id AND f.active
                WHERE v.id = :id
                """).param("id", visitId).query(Long.class).optional();
    }

    @Transactional
    public boolean lockNotificationVisit(Visitor visit) {
        boolean hasOffice = jdbc.sql("""
                SELECT o.id FROM offices o JOIN visitors v ON v.office_id = o.id
                WHERE v.id = :visit FOR SHARE OF o
                """).param("visit", visit.getId()).query(Long.class).optional().isPresent();
        if (hasOffice) {
            entityManager.refresh(visit, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        }
        return hasOffice;
    }

    public void auditNotificationDecision(Long visitId, String decision) {
        jdbc.sql("""
                INSERT INTO audit_events(actor_type, action, office_id, record_type, record_id)
                SELECT 'WHATSAPP', :action, office_id, 'VISIT', id FROM visitors WHERE id = :visit
                """).param("action", "VISIT_" + decision).param("visit", visitId).update();
    }

    public Optional<Visitor> notificationVisit(String messageSid) {
        return messageSid == null || messageSid.isBlank() ? Optional.empty() : visits.findByNotificationSid(messageSid);
    }

    public Optional<LocalDate> lastPriorVisit(Long visitId) {
        return jdbc.sql("""
                SELECT coalesce(past.visit_date, CAST(past.check_in_time AS date))
                FROM visitors current_visit JOIN visitors past
                  ON past.visitor_profile_id = current_visit.visitor_profile_id
                 AND past.office_id = current_visit.office_id
                 AND past.officer_tenure_id = current_visit.officer_tenure_id
                 AND (past.check_in_time, past.id) < (current_visit.check_in_time, current_visit.id)
                WHERE current_visit.id = :id AND past.check_in_time IS NOT NULL
                ORDER BY past.check_in_time DESC, past.id DESC LIMIT 1
                """).param("id", visitId).query((rs, row) -> rs.getObject(1, LocalDate.class)).optional();
    }

    public Optional<PassOfficer> passOfficer(Long visitId) {
        return jdbc.sql("""
                SELECT officer_name_snapshot AS name, officer_designation_snapshot AS designation
                FROM visitors WHERE id = :id
                """).param("id", visitId).query(PassOfficer.class).optional();
    }

    @Transactional
    public Optional<Visitor> checkout(HttpServletRequest request, Long id) {
        Scope scope = lockCurrentScope(request);
        jdbc.sql("""
                UPDATE visitors SET status = 'COMPLETED', check_out_time = :time
                WHERE id = :id AND office_id = :office AND officer_tenure_id = :tenure
                  AND check_out_time IS NULL AND status IN ('PENDING', 'APPROVED')
                """).param("id", id).param("office", scope.officeId()).param("tenure", scope.tenureId())
                .param("time", java.time.LocalDateTime.now(DailyVisitorCheckout.ZONE_ID)).update();
        return visits.findCurrentOfficeVisit(id, scope.officeId(), scope.tenureId());
    }

    public List<Visitor> list(HttpServletRequest request) {
        if (!enabled) {
            return visits.findAllByOrderByIdDesc();
        }
        Scope scope = requireScope(request);
        return visits.findCurrentOfficeVisits(scope.officeId(), scope.tenureId());
    }

    public Optional<Visitor> find(HttpServletRequest request, Long id) {
        if (!enabled) {
            return visits.findById(id);
        }
        var session = request.getSession(false);
        if ("SUPER_ADMIN".equals(session.getAttribute(com.vms.controller.AuthController.STAFF_ROLE_SESSION_ATTRIBUTE))) {
            return visits.findById(id);
        }
        Scope scope = requireScope(request);
        return visits.findCurrentOfficeVisit(id, scope.officeId(), scope.tenureId());
    }

    public List<Visitor> history(HttpServletRequest request, String mobile) {
        if (!enabled) {
            return visits.findByMobileNumberOrderByCheckInTimeDesc(mobile);
        }
        Scope scope = requireScope(request);
        List<Visitor> candidates = visits.findCurrentOfficeHistory(mobile, scope.officeId(), scope.tenureId());
        if (candidates.isEmpty()) {
            return candidates;
        }
        int profiles = jdbc.sql("""
                SELECT count(DISTINCT visitor_profile_id) FROM visitors
                WHERE mobile_number = :mobile AND office_id = :office AND officer_tenure_id = :tenure
                """).param("mobile", mobile).param("office", scope.officeId()).param("tenure", scope.tenureId())
                .query(Integer.class).single();
        if (profiles != 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Multiple visitor identities use this number. Confirm the visitor using their name and ID details.");
        }
        return candidates;
    }

    public Scope lockCurrentScope(HttpServletRequest request) {
        Scope expected = requireScope(request);
        jdbc.sql("SELECT id FROM offices WHERE id = :id FOR SHARE")
                .param("id", expected.officeId()).query(Long.class).single();
        Scope current = requireScope(request);
        if (!expected.tenureId().equals(current.tenureId()) || !expected.officeId().equals(current.officeId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Office assignment changed. Refresh the page.");
        }
        return current;
    }

    @Transactional
    public Visitor register(HttpServletRequest request, Visitor visit) {
        Scope scope = lockCurrentScope(request);
        if (!scope.officerName().equals(visit.getContactPerson())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "The current officer has changed. Refresh the form.");
        }
        long stationId = stations(scope).stream().filter(station -> station.name().equals(visit.getPoliceStation()))
                .map(Station::id).findFirst().orElseThrow(() ->
                        new ResponseStatusException(HttpStatus.BAD_REQUEST, "Select a station assigned to this office"));
        String mobile = visit.getMobileNumber();
        if (!mobile.matches("\\+91[0-9]{10}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a valid mobile number");
        }

        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:mobile, 0))")
                .param("mobile", mobile).query((rs, row) -> true).single();
        List<Long> matches = jdbc.sql("""
                SELECT DISTINCT p.id FROM visitor_profiles p JOIN visitors v ON v.visitor_profile_id = p.id
                WHERE p.normalized_mobile = :mobile AND lower(p.full_name) = lower(:name)
                  AND v.id_type = :type AND v.id_proof_last4 = :last4
                """).param("mobile", mobile).param("name", visit.getFullName())
                .param("type", visit.getIdType()).param("last4", visit.getIdProofLast4()).query(Long.class).list();
        if (matches.size() > 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Multiple matching identities require administrative review");
        }
        long profileId = matches.isEmpty() ? jdbc.sql("""
                INSERT INTO visitor_profiles (full_name, normalized_mobile) VALUES (:name, :mobile) RETURNING id
                """).param("name", visit.getFullName()).param("mobile", mobile).query(Long.class).single() : matches.get(0);
        int previous = jdbc.sql("""
                SELECT count(*) FROM visitors
                WHERE visitor_profile_id = :profile AND office_id = :office AND officer_tenure_id = :tenure
                """).param("profile", profileId).param("office", scope.officeId()).param("tenure", scope.tenureId())
                .query(Integer.class).single();
        visit.setPreviousVisitCount(previous);
        visit.setCurrentVisitNumber(previous + 1);
        visit.setTotalVisitCount(previous + 1);
        var session = request.getSession(false);
        visit.setLoggedBy((String) session.getAttribute(com.vms.controller.AuthController.STAFF_NAME_SESSION_ATTRIBUTE));
        Visitor saved = visits.saveAndFlush(visit);
        jdbc.sql("""
                UPDATE visitors SET visitor_profile_id = :profile, office_id = :office, officer_id = :officer,
                    officer_tenure_id = :tenure, police_station_id = :station, officer_name_snapshot = :officerName,
                    officer_designation_snapshot = :designation, office_name_snapshot = :officeName,
                    registered_by_user_id = :registrar, registration_login_id = :loginAudit, unit_id = :unit WHERE id = :id
                """).param("profile", profileId).param("office", scope.officeId()).param("officer", scope.officerId())
                .param("tenure", scope.tenureId()).param("station", stationId).param("officerName", scope.officerName())
                .param("designation", scope.designation()).param("officeName", scope.officeName()).param("id", saved.getId())
                .param("registrar", session.getAttribute(SessionAccessInterceptor.USER_ID))
                .param("loginAudit", session.getAttribute(SessionAccessInterceptor.LOGIN_AUDIT_ID), java.sql.Types.BIGINT)
                .param("unit", scope.unitId(), java.sql.Types.BIGINT)
                .update();
        return saved;
    }

    public record Scope(Long officeId, String officeName, Long tenureId, Long officerId,
                        String officerName, String designation, String serviceCategory, boolean portraitAvailable,
                        Long unitId, String division, String reportingAuthority) {}
    public record PassOfficer(String name, String designation) {}
    public record Station(Long id, String name, String nameKn) {}
}

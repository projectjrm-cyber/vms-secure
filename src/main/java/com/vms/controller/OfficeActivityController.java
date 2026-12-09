package com.vms.controller;

import com.vms.config.SessionAccessInterceptor;
import com.vms.service.OfficeVisitorAccess;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;

@RestController
@Profile("centralized")
@RequestMapping("/api/offices/activity")
public class OfficeActivityController {
    private final JdbcClient jdbc;
    private final OfficeVisitorAccess access;

    public OfficeActivityController(JdbcClient jdbc, OfficeVisitorAccess access) {
        this.jdbc = jdbc;
        this.access = access;
    }

    @GetMapping
    public List<Activity> activity(HttpServletRequest request, @RequestParam(defaultValue = "0") int page) {
        var session = request.getSession(false);
        if (session == null || !"OFFICER".equals(session.getAttribute(AuthController.STAFF_ROLE_SESSION_ATTRIBUTE))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        if (page < 0 || page > 100_000) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        Long userId = (Long) session.getAttribute(SessionAccessInterceptor.USER_ID);
        List<Long> own = access.operationalOffices(request).stream().map(OfficeVisitorAccess.Scope::officeId).toList();
        if (own.isEmpty()) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return jdbc.sql("""
                WITH allowed_offices AS (
                    SELECT id FROM offices WHERE active AND id IN (:own)
                    UNION
                    SELECT office_id FROM authorized_reporting_offices(:actor, 'OFFICE_ACTIVITY')
                ), session_offices AS (
                    SELECT l.id AS login_id, l.office_id FROM login_audit l
                    JOIN allowed_offices a ON a.id = l.office_id
                    UNION
                    SELECT v.registration_login_id, v.office_id FROM visitors v
                    JOIN allowed_offices a ON a.id = v.office_id WHERE v.registration_login_id IS NOT NULL
                ), activity AS (
                    SELECT l.id, s.office_id, l.user_id, l.login_time, l.logout_time, l.logged_hours AS duration,
                           l.login_time AS event_time, NULL::bigint AS visitor_id
                    FROM session_offices s JOIN login_audit l ON l.id = s.login_id
                    UNION ALL
                    SELECT v.id, v.office_id, v.registered_by_user_id, NULL, NULL, NULL, v.check_in_time, v.id
                    FROM visitors v JOIN allowed_offices a ON a.id = v.office_id
                    WHERE v.registration_login_id IS NULL AND v.registered_by_user_id IS NOT NULL
                )
                SELECT coalesce(u.username, 'User ' || a.user_id) AS username, a.login_time, a.logout_time, a.duration,
                       a.visitor_id IS NULL AS session_record, v.visitor_entries, v.officer_names,
                       coalesce(v.office_names, o.name) AS office_names
                FROM (SELECT * FROM activity ORDER BY event_time DESC NULLS LAST, id DESC, office_id, visitor_id NULLS FIRST
                      LIMIT 50 OFFSET :offset) a
                JOIN offices o ON o.id = a.office_id
                LEFT JOIN users u ON u.id = a.user_id
                LEFT JOIN LATERAL (
                    SELECT string_agg(concat_ws(' · ', v.full_name, 'Visit #' || v.id,
                               to_char(v.check_in_time, 'YYYY-MM-DD HH24:MI:SS')), chr(10)
                               ORDER BY v.check_in_time, v.id) AS visitor_entries,
                           string_agg(DISTINCT coalesce(v.officer_name_snapshot, v.contact_person), chr(10)
                               ORDER BY coalesce(v.officer_name_snapshot, v.contact_person)) AS officer_names,
                           string_agg(DISTINCT v.office_name_snapshot, chr(10) ORDER BY v.office_name_snapshot) AS office_names
                    FROM visitors v WHERE v.office_id = a.office_id AND (
                        (a.visitor_id IS NULL AND v.registration_login_id = a.id) OR v.id = a.visitor_id)
                ) v ON true
                ORDER BY a.event_time DESC NULLS LAST, a.id DESC, a.office_id, a.visitor_id NULLS FIRST
                """).param("own", own).param("actor", userId).param("offset", page * 50L).query(Activity.class).list();
    }

    public record Activity(String username, LocalDateTime loginTime, LocalDateTime logoutTime, String duration,
                           boolean sessionRecord, String visitorEntries, String officerNames, String officeNames) {}
}

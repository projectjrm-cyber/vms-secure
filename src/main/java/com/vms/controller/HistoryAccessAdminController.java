package com.vms.controller;

import com.vms.config.SessionAccessInterceptor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.OffsetDateTime;
import java.util.List;

@RestController
@Profile("centralized")
@RequestMapping("/api/admin")
public class HistoryAccessAdminController {
    private final JdbcClient jdbc;

    public HistoryAccessAdminController(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/history-grants/eligible-users")
    public List<EligibleUser> eligibleUsers() {
        return jdbc.sql("""
                SELECT u.id, coalesce(nullif(u.full_name, ''), u.username) AS name, u.role, o.name AS office_name
                FROM users u LEFT JOIN offices o ON o.id = u.office_id
                WHERE u.active AND (u.role = 'SUPER_ADMIN' OR o.office_type = 'COMMISSIONER' AND o.active)
                ORDER BY name, u.id
                """).query(EligibleUser.class).list();
    }

    @GetMapping("/history-grants")
    public List<Grant> grants(@RequestParam Long userId) {
        return jdbc.sql("""
                SELECT id, user_id, office_id, permission, authorization_reference, granted_at, expires_at, revoked_at
                FROM historical_access_grants WHERE user_id = :user ORDER BY id DESC LIMIT 100
                """).param("user", userId).query(Grant.class).list();
    }

    @PostMapping("/history-grants")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Long grant(@RequestBody NewGrant request, @SessionAttribute(SessionAccessInterceptor.USER_ID) Long admin) {
        if (request.userId() == null || request.permission() == null
                || !List.of("CURRENT_HISTORY", "PREVIOUS_HISTORY", "EXPORT_HISTORY").contains(request.permission())
                || request.authorizationReference() == null || request.authorizationReference().isBlank()
                || request.authorizationReference().length() > 255
                || request.expiresAt() != null && !request.expiresAt().isAfter(OffsetDateTime.now())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Provide a valid grant and departmental authorization reference");
        }
        boolean eligible = jdbc.sql("""
                SELECT EXISTS(
                    SELECT 1 FROM users u LEFT JOIN offices o ON o.id = u.office_id
                    WHERE u.id = :user AND u.active AND (u.role = 'SUPER_ADMIN'
                        OR (:permission <> 'EXPORT_HISTORY' AND o.office_type = 'COMMISSIONER' AND o.active)))
                """).param("user", request.userId()).param("permission", request.permission()).query(Boolean.class).single();
        if (!eligible) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "User is not eligible for this grant");
        if (request.officeId() != null && !jdbc.sql("SELECT EXISTS(SELECT 1 FROM offices WHERE id = :id)")
                .param("id", request.officeId()).query(Boolean.class).single()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown office");
        }

        String reference = request.authorizationReference().strip();
        Long id = jdbc.sql("""
                INSERT INTO historical_access_grants(user_id, office_id, permission, granted_by, authorization_reference, expires_at)
                VALUES (:user, :office, :permission, :admin, :ref, :expires) RETURNING id
                """).param("user", request.userId()).param("office", request.officeId(), java.sql.Types.BIGINT)
                .param("permission", request.permission()).param("admin", admin).param("ref", reference)
                .param("expires", request.expiresAt(), java.sql.Types.TIMESTAMP_WITH_TIMEZONE).query(Long.class).single();
        audit(admin, id, reference, "HISTORY_GRANT_CREATED");
        return id;
    }

    @DeleteMapping("/history-grants/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void revoke(@PathVariable Long id, @SessionAttribute(SessionAccessInterceptor.USER_ID) Long admin) {
        String reference = jdbc.sql("""
                UPDATE historical_access_grants SET revoked_at = now() WHERE id = :id AND revoked_at IS NULL
                RETURNING authorization_reference
                """).param("id", id).query(String.class).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        audit(admin, id, reference, "HISTORY_GRANT_REVOKED");
    }

    @GetMapping("/audit")
    public List<Event> auditEvents(@RequestParam(defaultValue = "0") int page) {
        if (page < 0 || page > 100_000) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        return jdbc.sql("""
                SELECT id, actor_user_id, actor_type, action, occurred_at, office_id, record_type, record_id,
                    authorization_reference, scope_summary
                FROM audit_events ORDER BY occurred_at DESC, id DESC LIMIT 50 OFFSET :offset
                """).param("offset", page * 50L).query(Event.class).list();
    }

    private void audit(Long admin, Long id, String reference, String action) {
        jdbc.sql("""
                INSERT INTO audit_events(actor_user_id, actor_type, action, record_type, record_id, authorization_reference)
                VALUES (:admin, 'USER', :action, 'HISTORY_GRANT', :id, :ref)
                """).param("admin", admin).param("id", id).param("ref", reference).param("action", action).update();
    }

    public record EligibleUser(Long id, String name, String role, String officeName) {}
    public record NewGrant(Long userId, Long officeId, String permission, String authorizationReference, OffsetDateTime expiresAt) {}
    public record Grant(Long id, Long userId, Long officeId, String permission, String authorizationReference,
                        OffsetDateTime grantedAt, OffsetDateTime expiresAt, OffsetDateTime revokedAt) {}
    public record Event(Long id, Long actorUserId, String actorType, String action, OffsetDateTime occurredAt,
                        Long officeId, String recordType, Long recordId, String authorizationReference, String scopeSummary) {}
}

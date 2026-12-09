package com.vms.service;

import com.vms.config.SessionAccessInterceptor;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;

@Service
@Profile("centralized")
public class VisitHandoverService {
    private final JdbcClient jdbc;
    private final OfficeVisitorAccess access;

    public VisitHandoverService(JdbcClient jdbc, OfficeVisitorAccess access) {
        this.jdbc = jdbc;
        this.access = access;
    }

    public Queue queue(HttpServletRequest request) {
        var scope = access.requireScope(request);
        var entries = jdbc.sql("""
                SELECT v.id, v.full_name, v.purpose, v.police_station, v.status, v.check_in_time
                FROM visit_handovers h JOIN visitors v ON v.id = h.visit_id
                WHERE h.successor_tenure_id = :tenure AND h.closed_at IS NULL
                  AND v.office_id = :office AND v.check_out_time IS NULL AND v.status IN ('PENDING', 'APPROVED')
                ORDER BY v.check_in_time DESC, v.id DESC
                """).param("office", scope.officeId()).param("tenure", scope.tenureId()).query(Entry.class).list();
        return new Queue(mayDecide(request, scope), entries);
    }

    @Transactional
    public void decide(HttpServletRequest request, Long id, String decision) {
        var scope = access.lockCurrentScope(request);
        Long actor = actor(request);
        if (!mayDecide(request, scope)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only the assigned officer may decide");
        }
        if (!"APPROVED".equals(decision) && !"REJECTED".equals(decision)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Select Approved or Rejected");
        }
        int changed = jdbc.sql("""
                UPDATE visitors v SET status = :decision, officer_decision = :decision, handled_by = 'OFFICER'
                WHERE v.id = :visit AND v.office_id = :office AND v.status = 'PENDING' AND v.check_out_time IS NULL
                  AND (v.officer_tenure_id = :tenure OR EXISTS (
                      SELECT 1 FROM visit_handovers h WHERE h.visit_id = v.id
                        AND h.closed_at IS NULL AND h.successor_tenure_id = :tenure))
                """).param("decision", decision).param("visit", id).param("office", scope.officeId())
                .param("tenure", scope.tenureId()).update();
        if (changed == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Pending visit not available for a decision");
        }
        if ("REJECTED".equals(decision)) {
            closeHandover(id, scope.tenureId());
        }
        audit(actor, scope.officeId(), id, "VISIT_" + decision);
    }

    @Transactional
    public void checkout(HttpServletRequest request, Long id) {
        var scope = access.lockCurrentScope(request);
        int changed = jdbc.sql("""
                UPDATE visitors v SET status = 'COMPLETED', check_out_time = :time
                WHERE v.id = :visit AND v.office_id = :office AND v.check_out_time IS NULL
                  AND v.status IN ('PENDING', 'APPROVED') AND EXISTS (
                    SELECT 1 FROM visit_handovers h WHERE h.visit_id = v.id AND h.closed_at IS NULL
                      AND h.successor_tenure_id = :tenure)
                """).param("time", LocalDateTime.now(DailyVisitorCheckout.ZONE_ID)).param("visit", id)
                .param("office", scope.officeId()).param("tenure", scope.tenureId()).update();
        if (changed == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Open handover not found");
        }
        closeHandover(id, scope.tenureId());
        audit(actor(request), scope.officeId(), id, "HANDOVER_CHECKED_OUT");
    }

    public boolean mayDecide(HttpServletRequest request, OfficeVisitorAccess.Scope scope) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM office_memberships m JOIN users u ON u.id = m.user_id
                               WHERE u.id = :actor AND u.active AND u.role = 'OFFICER'
                                 AND m.office_id = :office AND m.officer_tenure_id = :tenure
                                 AND m.starts_on <= CAST(now() AT TIME ZONE 'Asia/Kolkata' AS date)
                                 AND (m.ends_on IS NULL OR m.ends_on > CAST(now() AT TIME ZONE 'Asia/Kolkata' AS date)))
                """).param("actor", actor(request)).param("office", scope.officeId())
                .param("tenure", scope.tenureId()).query(Boolean.class).single();
    }

    private Long actor(HttpServletRequest request) {
        return (Long) request.getSession(false).getAttribute(SessionAccessInterceptor.USER_ID);
    }

    private void closeHandover(Long visit, Long tenure) {
        jdbc.sql("""
                UPDATE visit_handovers SET closed_at = now()
                WHERE visit_id = :visit AND successor_tenure_id = :tenure AND closed_at IS NULL
                """).param("visit", visit).param("tenure", tenure).update();
    }

    private void audit(Long actor, Long office, Long visit, String action) {
        jdbc.sql("""
                INSERT INTO audit_events(actor_user_id, actor_type, action, office_id, record_type, record_id)
                VALUES (:actor, 'USER', :action, :office, 'VISIT', :visit)
                """).param("actor", actor).param("action", action).param("office", office)
                .param("visit", visit).update();
    }

    public record Entry(Long id, String fullName, String purpose, String policeStation, String status,
                        LocalDateTime checkInTime) {}
    public record Queue(boolean mayDecide, List<Entry> entries) {}
}

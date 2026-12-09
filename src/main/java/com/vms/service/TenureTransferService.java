package com.vms.service;

import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

@Service
@Profile("migration")
public class TenureTransferService {
    private final JdbcClient jdbc;

    public TenureTransferService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<Tenure> history(Long officeId) {
        return jdbc.sql("""
                SELECT t.id, t.officer_id, CASE WHEN t.ends_on IS NULL THEN f.name ELSE t.officer_name_snapshot END AS officer_name, d.name AS designation,
                       t.starts_on, t.ends_on, t.closed_at, f.active AS officer_active
                FROM officer_tenures t JOIN officers f ON f.id = t.officer_id
                JOIN officer_designations d ON d.id = t.designation_id
                WHERE t.office_id = :office ORDER BY t.starts_on DESC, t.id DESC
                """).param("office", officeId).query(Tenure.class).list();
    }

    public List<Candidate> replacementCandidates() {
        return jdbc.sql("""
                SELECT f.id, f.name FROM officers f
                WHERE f.active
                ORDER BY f.name, f.id
                """).query(Candidate.class).list();
    }

    @Transactional
    public void setOfficerActive(Long officer, Long actor, Boolean active) {
        if (active == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Officer status is required");
        }
        Boolean previous = jdbc.sql("SELECT active FROM officers WHERE id = :id FOR UPDATE")
                .param("id", officer).query(Boolean.class).optional().orElseThrow(() ->
                        new ResponseStatusException(HttpStatus.NOT_FOUND, "Officer not found"));
        if (active.equals(previous)) {
            return;
        }
        if (!active && jdbc.sql("SELECT EXISTS(SELECT 1 FROM officer_tenures WHERE officer_id = :id AND ends_on IS NULL)")
                .param("id", officer).query(Boolean.class).single()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Replace the current incumbent before deactivation");
        }
        jdbc.sql("UPDATE officers SET active = :active WHERE id = :id")
                .param("id", officer).param("active", active).update();
        audit(actor, null, active ? "OFFICER_ACTIVATED" : "OFFICER_DEACTIVATED", "OFFICER", officer);
    }

    @Transactional
    public TransferResult transfer(Long officeId, Long actor, Transfer request) {
        if (request.incomingOfficerId() == null || request.expectedTenureId() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Select the incoming officer and current tenure");
        }
        jdbc.sql("SELECT id FROM offices WHERE id = :office AND active FOR UPDATE")
                .param("office", officeId).query(Long.class).optional().orElseThrow(() ->
                        new ResponseStatusException(HttpStatus.NOT_FOUND, "Active office not found"));
        Current current = jdbc.sql("""
                SELECT id, officer_id, designation_id, starts_on FROM officer_tenures
                WHERE office_id = :office AND ends_on IS NULL
                """).param("office", officeId).query(Current.class).optional().orElseThrow(() ->
                        new ResponseStatusException(HttpStatus.CONFLICT, "Office has no current tenure"));
        if (!current.id().equals(request.expectedTenureId()) || current.officerId().equals(request.incomingOfficerId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Refresh the current tenure and select a different officer");
        }
        Long incoming = jdbc.sql("""
                SELECT id FROM officers WHERE id = :id AND active FOR UPDATE
                """).param("id", request.incomingOfficerId()).query(Long.class).optional().orElseThrow(() ->
                        new ResponseStatusException(HttpStatus.CONFLICT, "Incoming officer must be active"));
        LocalDate today = LocalDate.now(DailyVisitorCheckout.ZONE_ID);
        if (today.isBefore(current.startsOn())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Current tenure has not begun");
        }

        List<Long> unresolved = jdbc.sql("""
                SELECT v.id FROM visitors v
                WHERE v.office_id = :office AND v.check_out_time IS NULL AND v.status IN ('PENDING', 'APPROVED')
                  AND (v.officer_tenure_id = :outgoing OR EXISTS (
                      SELECT 1 FROM visit_handovers h WHERE h.visit_id = v.id
                        AND h.successor_tenure_id = :outgoing AND h.closed_at IS NULL))
                ORDER BY v.id FOR UPDATE OF v
                """).param("office", officeId).param("outgoing", current.id()).query(Long.class).list();
        jdbc.sql("UPDATE officer_tenures t SET ends_on = :today, closed_at = now(), officer_name_snapshot = f.name FROM officers f WHERE t.id = :id AND f.id = t.officer_id")
                .param("today", today).param("id", current.id()).update();
        Long successor;
        try {
            successor = jdbc.sql("""
                    INSERT INTO officer_tenures (office_id, officer_id, designation_id, starts_on, officer_name_snapshot)
                    SELECT :office, id, :designation, :today, name FROM officers WHERE id = :officer RETURNING id
                    """).param("office", officeId).param("officer", incoming).param("designation", current.designationId())
                    .param("today", today).query(Long.class).single();
        } catch (DataIntegrityViolationException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Incoming officer already has a current tenure");
        }
        jdbc.sql("UPDATE officers SET designation_id = :designation WHERE id = :id")
                .param("designation", current.designationId()).param("id", incoming).update();

        List<Long> revokedUsers = jdbc.sql("""
                UPDATE office_memberships SET ends_on = greatest(starts_on, :today)
                WHERE officer_tenure_id = :tenure AND ends_on IS NULL RETURNING user_id
                """).param("today", today).param("tenure", current.id()).query(Long.class).list();
        jdbc.sql("UPDATE users SET office_id = NULL, officer_id = NULL WHERE office_id = :office AND officer_id = :officer")
                .param("office", officeId).param("officer", current.officerId()).update();
        jdbc.sql("""
                DELETE FROM organizational_permissions p WHERE p.office_id = :office AND p.user_id IN (
                    SELECT user_id FROM office_memberships WHERE officer_tenure_id = :tenure)
                """).param("office", officeId).param("tenure", current.id()).update();
        revokedUsers.forEach(userId -> audit(actor, officeId, "OUTGOING_OFFICER_ACCESS_REVOKED", "USER", userId));

        for (Long visit : unresolved) {
            jdbc.sql("UPDATE visit_handovers SET closed_at = now() WHERE visit_id = :id AND closed_at IS NULL")
                    .param("id", visit).update();
            jdbc.sql("""
                    INSERT INTO visit_handovers (visit_id, successor_tenure_id, assigned_by, decision_at_assignment, status_at_assignment)
                    SELECT id, :tenure, :actor, officer_decision, status FROM visitors WHERE id = :visit
                    """).param("visit", visit).param("tenure", successor).param("actor", actor).update();
            audit(actor, officeId, "VISIT_HANDED_OVER", "VISIT", visit);
        }
        audit(actor, officeId, "TENURE_CLOSED", "TENURE", current.id());
        audit(actor, officeId, "OFFICER_REPLACED", "TENURE", successor);
        return new TransferResult(current.id(), successor, unresolved.size(), revokedUsers.size());
    }

    private void audit(Long actor, Long office, String action, String type, Long recordId) {
        jdbc.sql("""
                INSERT INTO audit_events(actor_user_id, actor_type, action, office_id, record_type, record_id)
                VALUES (:actor, 'USER', :action, :office, :type, :record)
                """).param("actor", actor).param("action", action).param("office", office, java.sql.Types.BIGINT)
                .param("type", type).param("record", recordId).update();
    }

    private record Current(Long id, Long officerId, Long designationId, LocalDate startsOn) {}
    public record Tenure(Long id, Long officerId, String officerName, String designation, LocalDate startsOn,
                         LocalDate endsOn, OffsetDateTime closedAt, boolean officerActive) {}
    public record Candidate(Long id, String name) {}
    public record Transfer(Long expectedTenureId, Long incomingOfficerId) {}
    public record TransferResult(Long closedTenureId, Long newTenureId, int handedOverVisits, int revokedAccounts) {}
}

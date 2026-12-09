package com.vms.service;

import com.vms.config.SessionAccessInterceptor;
import com.vms.entity.Visitor;
import com.vms.repository.VisitorRepository;
import com.vms.storage.VisitorAttachments;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class VisitorRegistration {
    private final JdbcClient jdbc;
    private final VisitorRepository visitors;
    private final OfficeVisitorAccess offices;
    private final WhatsAppOutbox outbox;
    private final VisitorAttachments attachments;

    VisitorRegistration(JdbcClient jdbc, VisitorRepository visitors, OfficeVisitorAccess offices, WhatsAppOutbox outbox,
                        VisitorAttachments attachments) {
        this.jdbc = jdbc;
        this.visitors = visitors;
        this.offices = offices;
        this.outbox = outbox;
        this.attachments = attachments;
    }

    public record Result(Visitor visitor, String notificationStatus) {}
    private record Receipt(long actorId, long officeId, long visitId) {}

    @Transactional
    public Result save(HttpServletRequest request, Visitor visitor, UUID key, VisitorAttachments.Uploads uploads) {
        long actor = actor(request);
        long office = offices.enabled() ? offices.lockCurrentScope(request).officeId() : 0;
        boolean legacy = key == null;
        UUID requestKey = legacy ? legacyKey(actor, office, visitor, uploads) : key;
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:key, 1))")
                .param("key", requestKey.toString()).query((rs, row) -> true).single();
        var existing = lookup(requestKey, actor, office);
        if (existing.isPresent()) {
            Result result = existing.get();
            requireMatchingRegistration(visitor, result.visitor());
            return result;
        }

        attachments.write(visitor, uploads);
        Visitor saved = offices.enabled() ? offices.register(request, visitor) : saveLegacy(visitor);
        jdbc.sql("""
                INSERT INTO visitor_registration_keys(request_key, actor_id, office_id, visit_id, expires_at)
                VALUES (:key, :actor, :office, :visit, CASE WHEN :legacy THEN now() + interval '2 minutes' END)
                ON CONFLICT (request_key) DO UPDATE SET visit_id = EXCLUDED.visit_id, expires_at = EXCLUDED.expires_at
                WHERE visitor_registration_keys.expires_at <= now()
                """).param("key", requestKey).param("actor", actor).param("office", office)
                .param("visit", saved.getId()).param("legacy", legacy).update();
        outbox.enqueue(saved);
        return result(saved);
    }

    private UUID legacyKey(long actor, long office, Visitor visit, VisitorAttachments.Uploads uploads) {
        try {
            var digest = java.security.MessageDigest.getInstance("SHA-256");
            digest.update(java.nio.ByteBuffer.allocate(16).putLong(actor).putLong(office).array());
            for (String field : fields(visit)) {
                byte[] bytes = field.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.length).array());
                digest.update(bytes);
            }
            digest.update(java.nio.ByteBuffer.allocate(4).putInt(uploads.photo().bytes().length).array());
            digest.update(uploads.photo().bytes());
            if (uploads.proof() != null) digest.update(uploads.proof().bytes());
            return UUID.nameUUIDFromBytes(digest.digest());
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private Visitor saveLegacy(Visitor visitor) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:mobile, 0))")
                .param("mobile", visitor.getMobileNumber()).query((rs, row) -> true).single();
        int previous = Math.toIntExact(visitors.countByMobileNumber(visitor.getMobileNumber()));
        visitor.setPreviousVisitCount(previous);
        visitor.setCurrentVisitNumber(previous + 1);
        visitor.setTotalVisitCount(previous + 1);
        return visitors.saveAndFlush(visitor);
    }

    @Transactional(readOnly = true)
    public Optional<Result> receipt(HttpServletRequest request, UUID key) {
        return lookup(key, actor(request), offices.enabled() ? offices.requireScope(request).officeId() : 0);
    }

    private Optional<Result> lookup(UUID key, long actor, long office) {
        return jdbc.sql("""
                SELECT actor_id, office_id, visit_id FROM visitor_registration_keys
                WHERE request_key = :key AND (expires_at IS NULL OR expires_at > now())
                """).param("key", key).query(Receipt.class).optional().map(receipt -> {
                    if (receipt.actorId() != actor || receipt.officeId() != office) {
                        throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Registration reference not found");
                    }
                    return result(visitors.findById(receipt.visitId()).orElseThrow());
                });
    }

    private void requireMatchingRegistration(Visitor submitted, Visitor original) {
        if (!fields(submitted).equals(fields(original))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This registration reference was used for a different entry");
        }
    }

    private java.util.List<String> fields(Visitor visitor) {
        return java.util.Arrays.asList(visitor.getFullName(), visitor.getMobileNumber(), visitor.getPoliceStation(),
                visitor.getContactPerson(), visitor.getPurpose(), visitor.getIdType(), visitor.getIdProofLast4());
    }

    private long actor(HttpServletRequest request) {
        return (Long) request.getSession(false).getAttribute(SessionAccessInterceptor.USER_ID);
    }

    private Result result(Visitor visitor) {
        return new Result(visitor, outbox.status(visitor.getId()));
    }
}

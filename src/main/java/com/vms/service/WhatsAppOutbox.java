package com.vms.service;

import com.vms.entity.Officer;
import com.vms.entity.Visitor;
import com.vms.repository.OfficerRepository;
import com.vms.repository.VisitorRepository;
import com.vms.service.WhatsAppProvider.Name;
import com.vms.storage.FileStorage;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class WhatsAppOutbox {
    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final WhatsAppSettings settings;
    private final OfficeVisitorAccess offices;
    private final OfficerRepository officers;
    private final VisitorRepository visitors;
    private final WhatsAppService messaging;
    private final int maxAttempts;
    private final boolean workerEnabled;
    private final boolean photoEnabled;
    private final FileStorage storage;

    WhatsAppOutbox(JdbcClient jdbc, TransactionTemplate transactions, WhatsAppSettings settings,
                   OfficeVisitorAccess offices, OfficerRepository officers, VisitorRepository visitors,
                   WhatsAppService messaging, @Value("${vms.messaging.max-attempts:3}") int maxAttempts,
                   @Value("${vms.messaging.worker-enabled:true}") boolean workerEnabled, FileStorage storage,
                   @Value("${vms.messaging.photo-enabled:false}") boolean photoEnabled) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.settings = settings;
        this.offices = offices;
        this.officers = officers;
        this.visitors = visitors;
        this.messaging = messaging;
        this.maxAttempts = Math.max(1, Math.min(maxAttempts, 5));
        this.workerEnabled = workerEnabled;
        this.storage = storage;
        this.photoEnabled = photoEnabled;
    }

    void enqueue(Visitor visit) {
        String initial = "SKIPPED_DISABLED";
        if (settings.lockForDispatch().enabled()) {
            initial = "NO_RECIPIENT";
            if (offices.enabled()) {
                offices.notificationRoute(visit.getId())
                        .ifPresent(route -> queue(visit.getId(), route.recipient(), "OFFICER"));
            } else {
                Officer officer = officers.findByName(visit.getContactPerson());
                if (officer != null) {
                    queue(visit.getId(), officer.getMobileNumber(), "OFFICER");
                    if (officer.isHasPA()) queue(visit.getId(), officer.getPaMobileNumber(), "PA");
                }
            }
        }
        jdbc.sql("UPDATE visitors SET registration_notification_status = :status WHERE id = :visit")
                .param("status", initial).param("visit", visit.getId()).update();
    }

    private void queue(long visit, String number, String role) {
        String recipient = recipient(number);
        if (Officer.DEMO_MOBILE_NUMBER.equals(recipient)) return;
        if (!recipient.matches("[+][1-9][0-9]{7,14}")) return;
        jdbc.sql("""
                INSERT INTO whatsapp_outbox(visit_id, recipient, recipient_role)
                VALUES (:visit, :recipient, :role) ON CONFLICT (visit_id, recipient) DO NOTHING
                """).param("visit", visit).param("recipient", recipient).param("role", role).update();
    }

    private String recipient(String number) {
        return number == null ? "" : number.replaceFirst("^whatsapp:", "").replaceAll("[\\s()\\-]", "");
    }

    public String status(long visit) {
        List<String> states = jdbc.sql("SELECT status FROM whatsapp_outbox WHERE visit_id = :visit")
                .param("visit", visit).query(String.class).list();
        if (states.isEmpty()) {
            return jdbc.sql("SELECT coalesce(registration_notification_status, 'NO_NOTIFICATION_RECORD') FROM visitors WHERE id = :visit")
                    .param("visit", visit).query(String.class).optional().orElse("NO_NOTIFICATION_RECORD");
        }
        if (states.contains("QUEUED") || states.contains("DISPATCHING")) return "QUEUED";
        if (states.stream().distinct().count() == 1) return states.get(0);
        if (states.stream().allMatch(state -> state.equals("DELIVERED") || state.equals("SUBMITTED"))) return "SUBMITTED";
        return "MIXED";
    }

    @Scheduled(fixedDelayString = "${vms.messaging.poll-ms:2000}")
    public void scheduledDispatch() {
        if (workerEnabled) process();
    }

    void process() {
        Job job = transactions.execute(transaction -> claim());
        if (job == null) return;

        Outcome outcome = dispatch(job);
        transactions.executeWithoutResult(transaction -> finish(job, outcome));
    }

    private Job claim() {
        var active = settings.lockForDispatch();
        jdbc.sql("""
                UPDATE whatsapp_outbox SET status = 'UNKNOWN'
                WHERE status = 'DISPATCHING' AND claimed_at < now() - interval '2 minutes'
                """).update();
        if (!active.enabled()) return null;
        jdbc.sql("""
                UPDATE whatsapp_outbox SET status = 'SKIPPED_PROVIDER'
                WHERE status = 'QUEUED' AND provider IS NOT NULL AND provider <> :provider
                """).param("provider", active.provider().name()).update();
        return jdbc.sql("""
                WITH next AS (
                    SELECT id FROM whatsapp_outbox WHERE status = 'QUEUED' AND available_at <= now()
                    ORDER BY available_at, id LIMIT 1 FOR UPDATE SKIP LOCKED
                )
                UPDATE whatsapp_outbox w SET status = 'DISPATCHING', claimed_at = now(),
                    attempts = attempts + 1, provider = :provider
                FROM next WHERE w.id = next.id
                RETURNING w.id, w.visit_id, w.recipient, w.recipient_role, w.attempts
                """).param("provider", active.provider().name())
                .query((rs, row) -> new Job(rs.getLong(1), rs.getLong(2), rs.getString(3),
                        rs.getString(4), rs.getInt(5), active.provider())).optional().orElse(null);
    }

    private Outcome dispatch(Job job) {
        try {
            if (!settings.current().enabled()) return new Outcome("SKIPPED_DISABLED", null);
            Visitor visit = visitors.findById(job.visitId()).orElse(null);
            if (visit == null || visit.getCheckOutTime() != null
                    || visit.getStatus() != com.vms.enums.VisitorStatus.PENDING) {
                return new Outcome("SKIPPED_VISIT", null);
            }
            String template = null;
            if (offices.enabled()) {
                var route = offices.notificationRoute(job.visitId())
                        .filter(current -> current.recipient().equals(job.recipient()));
                if (route.isEmpty()) return new Outcome("SKIPPED_ROUTE", null);
                template = route.get().templateSid();
            } else {
                Officer officer = officers.findByName(visit.getContactPerson());
                if (officer == null) return new Outcome("SKIPPED_ROUTE", null);
                String current = "PA".equals(job.role())
                        ? (officer.isHasPA() ? officer.getPaMobileNumber() : null)
                        : officer.getMobileNumber();
                if (!job.recipient().equals(recipient(current))) return new Outcome("SKIPPED_ROUTE", null);
            }
            if (settings.mock()) return new Outcome("SUBMITTED", "MOCK-" + java.util.UUID.randomUUID());
            var provider = settings.provider(job.provider());
            if (!provider.configured()) return new Outcome("FAILED_CONFIGURATION", null);
            List<String> variables = messaging.variables(visit);
            if (photoEnabled) {
                var photo = storage.sharePhoto(visit.getPhotoKey());
                if (photo.isEmpty()) return new Outcome("FAILED_CONFIGURATION", null);
                variables = new java.util.ArrayList<>(variables);
                variables.add(photo.get().toString());
            }
            return new Outcome("SUBMITTED", provider.send(job.recipient(), template, variables, job.id()));
        } catch (WhatsAppProvider.Rejected ex) {
            if (ex.retryable() && job.attempts() < maxAttempts) return new Outcome("QUEUED", null);
            return new Outcome(ex.ambiguous() ? "UNKNOWN" : "FAILED", null);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return new Outcome("UNKNOWN", null);
        } catch (Exception ex) {
            // A lost response can mean the provider accepted the message.
            return new Outcome("UNKNOWN", null);
        }
    }

    private void finish(Job job, Outcome outcome) {
        boolean enabled = settings.lockForDispatch().enabled();
        String status = !enabled && outcome.status().equals("QUEUED") ? "SKIPPED_DISABLED" : outcome.status();
        int updated = jdbc.sql("""
                UPDATE whatsapp_outbox SET status = :status, message_id = :message,
                    available_at = now() + :delay * interval '1 second'
                WHERE id = :id AND status = 'DISPATCHING'
                """).param("status", status).param("message", outcome.messageId(), java.sql.Types.VARCHAR)
                .param("delay", 15 * job.attempts()).param("id", job.id()).update();
        if (outcome.messageId() != null && job.provider() == Name.TWILIO
                && (updated == 1 || callbackVisit(job.provider(), outcome.messageId(), job.recipient()).filter(id -> id == job.visitId()).isPresent())) {
            if (offices.enabled()) {
                offices.recordNotification(job.visitId(), outcome.messageId(), job.recipient());
            } else {
                String column = "PA".equals(job.role()) ? "pa_whatsapp_message_sid" : "whatsapp_message_sid";
                jdbc.sql("UPDATE visitors SET " + column + " = :message WHERE id = :visit")
                        .param("message", outcome.messageId()).param("visit", job.visitId()).update();
            }
        }
    }

    public Optional<Long> callbackVisit(Name provider, String messageId, String sender) {
        if (messageId == null || messageId.isBlank()) return Optional.empty();
        return jdbc.sql("""
                SELECT visit_id FROM whatsapp_outbox
                WHERE provider = :provider AND message_id = :message AND recipient = :sender
                """).param("provider", provider.name()).param("message", messageId)
                .param("sender", sender).query(Long.class).optional();
    }

    public void delivery(Name provider, String messageId, String status, Long jobId) {
        String state = switch (status) {
            case "delivered", "read" -> "DELIVERED";
            case "failed", "undelivered" -> "FAILED";
            case "sent" -> "SUBMITTED";
            default -> null;
        };
        if (state == null || messageId.isBlank()) return;
        jdbc.sql("""
                UPDATE whatsapp_outbox SET status = :status, message_id = :message
                WHERE provider = :provider
                  AND (message_id = :message OR (id = :job AND message_id IS NULL
                                                AND status IN ('DISPATCHING', 'UNKNOWN')))
                  AND (status IN ('DISPATCHING', 'UNKNOWN', 'SUBMITTED')
                       OR (status = 'FAILED' AND :status = 'DELIVERED'))
                """).param("status", state).param("provider", provider.name())
                .param("message", messageId).param("job", jobId, java.sql.Types.BIGINT).update();
    }

    private record Job(long id, long visitId, String recipient, String role, int attempts, Name provider) {}
    private record Outcome(String status, String messageId) {}
}

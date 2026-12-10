package com.vms.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.twilio.security.RequestValidator;
import com.vms.config.TwilioConfig;
import com.vms.entity.Officer;
import com.vms.entity.Visitor;
import com.vms.enums.VisitorStatus;
import com.vms.repository.OfficerRepository;
import com.vms.repository.VisitorRepository;
import com.vms.service.MetaWhatsAppProvider;
import com.vms.service.OfficeVisitorAccess;
import com.vms.service.WhatsAppOutbox;
import com.vms.service.WhatsAppProvider.Name;
import com.vms.service.WhatsAppService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/whatsapp")
public class WhatsAppWebhookController {
    private final TwilioConfig twilio;
    private final MetaWhatsAppProvider meta;
    private final OfficeVisitorAccess offices;
    private final VisitorRepository visitors;
    private final OfficerRepository officers;
    private final WhatsAppOutbox outbox;
    private final WhatsAppService messaging;
    private final EntityManager entityManager;
    private final ObjectMapper json;
    private final List<String> callbackBases;

    public WhatsAppWebhookController(TwilioConfig twilio, MetaWhatsAppProvider meta, OfficeVisitorAccess offices,
                                     VisitorRepository visitors, OfficerRepository officers, WhatsAppOutbox outbox,
                                     WhatsAppService messaging, EntityManager entityManager, ObjectMapper json,
                                     @Value("${vms.links.public-base-url}") String publicUrl,
                                     @Value("${VMS_TWILIO_CALLBACK_BASE_URLS:}") String previousUrls) {
        this.twilio = twilio;
        this.meta = meta;
        this.offices = offices;
        this.visitors = visitors;
        this.officers = officers;
        this.outbox = outbox;
        this.messaging = messaging;
        this.entityManager = entityManager;
        this.json = json;
        callbackBases = java.util.stream.Stream.concat(java.util.stream.Stream.of(publicUrl),
                        java.util.Arrays.stream(previousUrls.split(",")))
                .map(String::trim).filter(url -> !url.isEmpty())
                .map(url -> url.replaceFirst("/+$", "") + "/api/whatsapp").distinct().toList();
    }

    @Transactional
    @PostMapping(value = "/webhook", consumes = "application/x-www-form-urlencoded")
    public void twilioReply(HttpServletRequest request, @RequestParam("From") String from,
                            @RequestParam(value = "Body", required = false) String body,
                            @RequestParam(value = "OriginalRepliedMessageSid", required = false) String originalSid,
                            @RequestParam(value = "ButtonPayload", required = false) String payload) {
        verifyTwilio(request, "/webhook");
        respond(Name.TWILIO, originalSid, from.replaceFirst("^whatsapp:", "").trim(), body, payload);
    }

    @PostMapping(value = "/status", consumes = "application/x-www-form-urlencoded")
    public void twilioStatus(HttpServletRequest request, @RequestParam("MessageSid") String sid,
                             @RequestParam("MessageStatus") String status) {
        verifyTwilio(request, "/status");
        outbox.delivery(Name.TWILIO, sid, status, callbackJob(request.getQueryString(), "job="));
    }

    @GetMapping("/meta/webhook")
    public String verifyMeta(@RequestParam("hub.mode") String mode, @RequestParam("hub.verify_token") String token,
                             @RequestParam("hub.challenge") String challenge) {
        var callback = meta.callback();
        if (!"subscribe".equals(mode) || callback.verifyToken().isBlank() || !equal(callback.verifyToken(), token)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        return challenge;
    }

    @Transactional
    @PostMapping(value = "/meta/webhook", consumes = "application/json")
    public void metaCallback(@RequestHeader(value = "X-Hub-Signature-256", defaultValue = "") String signature,
                             @RequestBody byte[] body) throws IOException, GeneralSecurityException {
        var callback = meta.callback();
        if (callback.appSecret().isBlank()) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(callback.appSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        if (!equal("sha256=" + HexFormat.of().formatHex(mac.doFinal(body)), signature)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        for (JsonNode entry : json.readTree(body).path("entry")) {
            for (JsonNode change : entry.path("changes")) {
                JsonNode value = change.path("value");
                if (!"messages".equals(change.path("field").asText()) || callback.phoneId().isBlank()
                        || !callback.phoneId().equals(value.path("metadata").path("phone_number_id").asText())) continue;
                for (JsonNode status : value.path("statuses")) {
                    outbox.delivery(Name.META, status.path("id").asText(), status.path("status").asText(),
                            callbackJob(status.path("biz_opaque_callback_data").asText(), "vms-"));
                }
                for (JsonNode message : value.path("messages")) {
                    respond(Name.META, message.path("context").path("id").asText(),
                            "+" + message.path("from").asText(), message.path("text").path("body").asText(),
                            message.path("button").path("payload").asText());
                }
            }
        }
    }

    private void verifyTwilio(HttpServletRequest request, String path) {
        String signature = request.getHeader("X-Twilio-Signature");
        String query = request.getQueryString();
        Map<String, String> parameters = new HashMap<>();
        request.getParameterMap().forEach((key, values) -> parameters.put(key, values[0]));
        if (query != null) {
            if (!"/status".equals(path) || callbackJob(query, "job=") == null
                    || request.getParameterValues("job") == null || request.getParameterValues("job").length != 1) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            }
            parameters.remove("job");
        }
        String authToken = twilio.getAuthToken();
        if (authToken.isBlank() || signature == null) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        var validator = new RequestValidator(authToken);
        String endpoint = query == null ? path : path + "?" + query;
        if (callbackBases.stream().noneMatch(base -> validator.validate(base + endpoint, parameters, signature))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
    }

    private Long callbackJob(String reference, String prefix) {
        if (reference == null || !reference.startsWith(prefix)) return null;
        String id = reference.substring(prefix.length());
        if (!id.matches("[1-9][0-9]{0,18}")) return null;
        try {
            return Long.valueOf(id);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static boolean equal(String expected, String actual) {
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), actual.getBytes(StandardCharsets.UTF_8));
    }

    private void respond(Name provider, String sid, String sender, String body, String payload) {
        String decision = normalizeAction(payload);
        if (decision == null) decision = normalizeAction(body);
        if (decision == null) return;

        Long payloadId = payloadVisit(payload);
        Long correlated = outbox.callbackVisit(provider, sid, sender).orElse(null);
        Visitor visit;
        if (correlated != null) {
            visit = visitors.findById(correlated).orElse(null);
        } else if (provider == Name.TWILIO && sid != null && !sid.isBlank()) {
            visit = offices.enabled() ? offices.notificationVisit(sid).orElse(null)
                    : visitors.findByWhatsappMessageSid(sid)
                            .or(() -> visitors.findByPaWhatsappMessageSid(sid)).orElse(null);
        } else if (provider == Name.TWILIO && !offices.enabled() && payloadId != null) {
            visit = visitors.findById(payloadId).orElse(null);
            if (visit != null && visit.getWhatsappMessageSid() == null && visit.getPaWhatsappMessageSid() == null) return;
        } else {
            return;
        }
        if (visit == null || (payloadId != null && !payloadId.equals(visit.getId()))) return;

        if (offices.enabled()) {
            if (!offices.lockNotificationVisit(visit) || offices.notificationRoute(visit.getId())
                    .filter(route -> sender.equals(route.recipient())).isEmpty()) return;
            if (correlated == null && (!sid.equals(visit.getWhatsappMessageSid())
                    || !offices.isNotificationRecipient(visit.getId(), sender))) return;
        } else {
            entityManager.refresh(visit, LockModeType.PESSIMISTIC_WRITE);
        }
        processDecision(provider, visit, sender, decision);
    }

    private Long payloadVisit(String payload) {
        if (payload == null || !payload.matches(".*_[0-9]+")) return null;
        try {
            return Long.parseLong(payload.substring(payload.lastIndexOf('_') + 1));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private String normalizeAction(String raw) {
        if (raw == null) return null;
        String value = raw.trim().toUpperCase(Locale.ROOT);
        if (value.matches("(ACCEPT|APPROVE|APPROVED)(_[0-9]+)?")) return "APPROVED";
        if (value.matches("(REJECT|REJECTED)(_[0-9]+)?")) return "REJECTED";
        if (value.matches("MEET([ _]?PA|_[0-9]+)")) return "MEET_PA";
        return null;
    }

    private void processDecision(Name provider, Visitor visit, String sender, String decision) {
        if (visit.getCheckOutTime() != null || visit.getStatus() == VisitorStatus.COMPLETED
                || visit.getStatus() == VisitorStatus.CHECKED_OUT) return;

        Officer officer = offices.enabled()
                ? offices.currentNotificationOfficer(visit.getId()).flatMap(officers::findById).orElse(null)
                : officers.findByName(visit.getContactPerson());
        if (officer == null) return;

        boolean incumbent = offices.enabled() || sender.equals(officer.getMobileNumber());
        boolean pa = !offices.enabled() && officer.isHasPA() && sender.equals(officer.getPaMobileNumber());
        if (!incumbent && !pa) return;
        if ("OFFICER".equals(visit.getHandledBy()) && (visit.getStatus() == VisitorStatus.APPROVED
                || visit.getStatus() == VisitorStatus.REJECTED)) return;
        if (decision.equals(visit.getOfficerDecision())
                || (!incumbent && "PA".equals(visit.getHandledBy()))
                || (!incumbent && "OFFICER".equals(visit.getHandledBy()) && !"MEET_PA".equals(visit.getOfficerDecision()))) {
            return;
        }

        visit.setOfficerDecision(decision);
        visit.setHandledBy(incumbent ? "OFFICER" : "PA");
        visit.setStatus("MEET_PA".equals(decision) ? VisitorStatus.PENDING : VisitorStatus.valueOf(decision));
        visitors.save(visit);
        if (offices.enabled()) offices.auditNotificationDecision(visit.getId(), decision);

        if (provider == Name.TWILIO) {
            String message = "Visitor request " + visit.getId() + ": " + decision.replace('_', ' ');
            messaging.sendWhatsApp(sender, message);
            if (!offices.enabled() && incumbent && officer.isHasPA()) {
                messaging.sendWhatsApp(officer.getPaMobileNumber(), message);
            } else if (!incumbent) {
                messaging.sendWhatsApp(officer.getMobileNumber(), message);
            }
        }
    }
}

package com.vms.controller;

import com.twilio.security.RequestValidator;
import com.vms.config.TwilioConfig;
import com.vms.entity.Officer;
import com.vms.entity.Visitor;
import com.vms.enums.VisitorStatus;
import com.vms.repository.OfficerRepository;
import com.vms.repository.VisitorRepository;
import com.vms.service.WhatsAppService;
import com.vms.service.OfficeVisitorAccess;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

@RestController
@RequestMapping("/api/whatsapp")
public class WhatsAppWebhookController {

    @Autowired
    private VisitorRepository visitorRepository;

    @Autowired
    private OfficerRepository officerRepository;

    @Autowired
    private WhatsAppService whatsAppService;

    private final TwilioConfig twilioConfig;
    private final OfficeVisitorAccess officeAccess;
    private final String publicBaseUrl;

    public WhatsAppWebhookController(TwilioConfig twilioConfig, OfficeVisitorAccess officeAccess,
                                     @Value("${vms.links.public-base-url}") String publicBaseUrl) {
        this.twilioConfig = twilioConfig;
        this.officeAccess = officeAccess;
        this.publicBaseUrl = publicBaseUrl.replaceFirst("/+$", "");
    }

    @Transactional
    @PostMapping(value = "/webhook", consumes = "application/x-www-form-urlencoded")
    public void handleTwilioResponse(HttpServletRequest request, @RequestParam(value = "Body", required = false) String body,
                                     @RequestParam("From") String fromMobile,
                                     @RequestParam(value = "OriginalRepliedMessageSid", required = false) String originalSid,
                                     @RequestParam(value = "ButtonPayload", required = false) String buttonPayload) {

        String token = twilioConfig.getAuthToken();
        String signature = request.getHeader("X-Twilio-Signature");
        Map<String, String> parameters = new HashMap<>();
        request.getParameterMap().forEach((key, values) -> parameters.put(key, values[0]));
        if (token.isBlank() || signature == null || !new RequestValidator(token)
                .validate(publicBaseUrl + "/api/whatsapp/webhook", parameters, signature)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }

        String senderMobile = fromMobile.replace("whatsapp:", "").trim();
        String cleanBody = body != null ? body.trim() : "";
        String parsedAction = normalizeAction(cleanBody);
        if (parsedAction == null && buttonPayload != null) {
            parsedAction = normalizeAction(buttonPayload.trim());
        }
        final String normalizedAction = parsedAction;
        if (officeAccess.enabled()) {
            if (normalizedAction != null) {
                Long payloadId = extractVisitorIdFromPayload(buttonPayload);
                officeAccess.notificationVisit(originalSid)
                        .filter(visit -> payloadId == null || payloadId.equals(visit.getId()))
                        .filter(officeAccess::lockNotificationVisit)
                        .filter(visit -> officeAccess.currentNotificationOfficer(visit.getId())
                                .flatMap(officerRepository::findById)
                                .filter(officer -> (originalSid.equals(visit.getWhatsappMessageSid())
                                        && senderMobile.equals(officer.getMobileNumber()))
                                        || (originalSid.equals(visit.getPaWhatsappMessageSid()) && officer.isHasPA()
                                        && senderMobile.equals(officer.getPaMobileNumber())))
                                .isPresent())
                        .ifPresent(visit -> processStatusUpdate(visit, normalizedAction, fromMobile));
            }
            return;
        }


        try {
            // 1. MATCH BY VISITOR ID EMBEDDED IN BUTTON PAYLOAD (e.g., Accept_101, Reject_101, Meet_101)
            Long payloadVisitorId = extractVisitorIdFromPayload(buttonPayload);
            if (payloadVisitorId != null && normalizedAction != null) {
                Optional<Visitor> visitorById = visitorRepository.findById(payloadVisitorId);
                if (visitorById.isPresent()) {
                    processStatusUpdate(visitorById.get(), normalizedAction, fromMobile);
                    return;
                }
            }

            // 2. MATCH BY SID (Most Accurate for direct replies)
            if (originalSid != null && !originalSid.isEmpty()) {
                Optional<Visitor> visitorBySid = visitorRepository.findByWhatsappMessageSid(originalSid);
                if (visitorBySid.isPresent() && normalizedAction != null) {
                    processStatusUpdate(visitorBySid.get(), normalizedAction, fromMobile);
                    return;
                }
            }

            // 3. FALLBACK: MATCH BY SENDER'S MOST RECENT VISITOR
            if (normalizedAction != null) {
                Optional<Officer> officerOpt = officerRepository.findByMobileNumber(senderMobile);

                // Check if sender is a PA
                if (officerOpt.isEmpty()) {
                    officerOpt = officerRepository.findAll().stream()
                            .filter(o -> senderMobile.equals(o.getPaMobileNumber()))
                            .findFirst();
                }

                if (officerOpt.isPresent()) {
                    visitorRepository.findTopByContactPersonOrderByIdDesc(officerOpt.get().getName())
                            .ifPresent(v -> processStatusUpdate(v, normalizedAction, fromMobile));
                    return;
                }
            }

            whatsAppService.sendWhatsApp(fromMobile, "⚠️ Request not recognized. Please use APPROVE, REJECT, or MEET PA.");

        } catch (Exception e) {
            System.err.println("Webhook error: " + e.getMessage());
        }
    }

    private Long extractVisitorIdFromPayload(String payload) {
        if (payload == null || !payload.contains("_")) return null;
        try {
            String[] parts = payload.trim().split("_");
            String lastPart = parts[parts.length - 1];
            if (lastPart.matches("^\\d+$")) {
                return Long.parseLong(lastPart);
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private String normalizeAction(String rawInput) {
        if (rawInput == null || rawInput.isBlank()) return null;
        String upper = rawInput.trim().toUpperCase().replaceAll("\\s+", " ");
        if (upper.equals("ACCEPT") || upper.equals("APPROVE") || upper.equals("APPROVED")
                || upper.startsWith("ACCEPT_") || upper.startsWith("APPROVE_")) {
            return "APPROVED";
        }
        if (upper.equals("REJECT") || upper.equals("REJECTED") || upper.startsWith("REJECT_")) {
            return "REJECTED";
        }
        if (upper.equals("MEET PA") || upper.equals("MEET_PA") || upper.equals("MEETPA")
                || upper.startsWith("MEET_")) {
            return "MEET_PA";
        }
        return null;
    }

    private void processStatusUpdate(Visitor visitor, String decision, String fromMobile) {
        if (visitor.getCheckOutTime() != null || visitor.getStatus() == VisitorStatus.COMPLETED
                || visitor.getStatus() == VisitorStatus.CHECKED_OUT) {
            return;
        }

        String senderClean = fromMobile.replace("whatsapp:", "").trim();
        Officer officer = officeAccess.enabled()
                ? officeAccess.currentNotificationOfficer(visitor.getId()).flatMap(officerRepository::findById).orElse(null)
                : officerRepository.findByName(visitor.getContactPerson());
        if (officer == null) return;

        boolean isOfficer = senderClean.equals(officer.getMobileNumber());
        boolean isPA = officer.isHasPA() && senderClean.equals(officer.getPaMobileNumber());

        // --- HIERARCHY LOGIC ---

        // RULE 1: If Officer has already acted with a final decision (APPROVED/REJECTED), PA is BLOCKED.
        if (isPA && "OFFICER".equalsIgnoreCase(visitor.getHandledBy())
                && !"MEET_PA".equalsIgnoreCase(visitor.getOfficerDecision())) {
            whatsAppService.sendWhatsApp(fromMobile, "🚫 *Action Denied*\nThe Officer has already personally *" +
                    visitor.getStatus() + "* this visitor.");
            return;
        }

        // RULE 2: Prevent duplicate click of the exact same decision
        if (decision.equalsIgnoreCase(visitor.getOfficerDecision())) {
            whatsAppService.sendWhatsApp(fromMobile, "ℹ️ Visitor is already marked as *" + decision.replace("_", " ") + "*.");
            return;
        }

        // RULE 3: PA cannot change their own previous decision (only Officer can override)
        if (isPA && "PA".equalsIgnoreCase(visitor.getHandledBy())) {
            whatsAppService.sendWhatsApp(fromMobile, "🚫 You have already processed this request. Only the Officer can override it.");
            return;
        }

        // --- EXECUTE UPDATE ---
        visitor.setOfficerDecision(decision);
        visitor.setHandledBy(isOfficer ? "OFFICER" : "PA");

        String confirmMsg;
        String syncMsg;

        if ("MEET_PA".equals(decision)) {
            // Do NOT mark as APPROVED or REJECTED; keep lifecycle status PENDING
            visitor.setStatus(VisitorStatus.PENDING);
            visitorRepository.save(visitor);

            confirmMsg = "Confirmed! *" + visitor.getFullName() + "* has been directed to *Meet PA*.";

            syncMsg = "📢 *VMS Sync Update*\n" +
                    "Visitor: " + visitor.getFullName() + "\n" +
                    "Police Station: " + (visitor.getPoliceStation() != null ? visitor.getPoliceStation() : "N/A") + "\n" +
                    "Decision: *Meet PA – Officer Unavailable*\n" +
                    "Handled by: " + (isOfficer ? "Officer" : "PA");
        } else {
            VisitorStatus newStatus = "APPROVED".equals(decision) ? VisitorStatus.APPROVED : VisitorStatus.REJECTED;
            visitor.setStatus(newStatus);
            visitorRepository.save(visitor);

            String statusLabel = (newStatus == VisitorStatus.APPROVED) ? "Approved" : "Rejected";
            confirmMsg = "Confirmed! " + visitor.getFullName() + " is now *" + statusLabel + "*.";

            syncMsg = "📢 *VMS Sync Update*\n" +
                    "Visitor: " + visitor.getFullName() + "\n" +
                    "Status: " + statusLabel + "\n" +
                    "Handled by: " + (isOfficer ? "Officer" : "PA");
        }

        if (officeAccess.enabled()) {
            officeAccess.auditNotificationDecision(visitor.getId(), decision);
        }
        whatsAppService.sendWhatsApp(fromMobile, confirmMsg);

        // --- SYNC NOTIFICATIONS ---
        if (isOfficer && officer.isHasPA() && officer.getPaMobileNumber() != null) {
            whatsAppService.sendWhatsApp(officer.getPaMobileNumber(), syncMsg);
        } else if (isPA) {
            whatsAppService.sendWhatsApp(officer.getMobileNumber(), syncMsg);
        }
    }
}

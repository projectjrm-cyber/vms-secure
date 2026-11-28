package com.vms.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.twilio.Twilio;
import com.twilio.rest.api.v2010.account.Message;
import com.twilio.type.PhoneNumber;
import com.vms.config.TwilioConfig;
import com.vms.entity.Officer;
import com.vms.entity.Visitor;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Map;

@Service
public class WhatsAppService {

    private final TwilioConfig twilioConfig;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Value("${twilio.template_sid:HX556233983c6c61ab4fc762a16c46b111}")
    private String templateSid;

    private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ofPattern("dd-MM-yyyy");

    @Autowired
    public WhatsAppService(TwilioConfig twilioConfig) {
        this.twilioConfig = twilioConfig;
    }

    @PostConstruct
    public void initTwilio() {
        Twilio.init(twilioConfig.getAccountSid(), twilioConfig.getAuthToken());
    }

    /**
     * Logic for sending notifications to the Officer and their PA (if assigned) when a visitor arrives.
     */
    public Map<String, String> notifyOfficerAndPA(Visitor visitor, Officer officer, String publicBaseUrl) {
        Map<String, String> sids = new HashMap<>();

        // 1. Send to Officer
        if (officer.getMobileNumber() != null) {
            String officerSid = sendVisitorNotification(visitor, publicBaseUrl, officer.getMobileNumber());
            if (officerSid != null) sids.put("OFFICER", officerSid);
        }

        // 2. Send to PA if they exist
        if (officer.isHasPA() && officer.getPaMobileNumber() != null) {
            String paSid = sendVisitorNotification(visitor, publicBaseUrl, officer.getPaMobileNumber());
            if (paSid != null) sids.put("PA", paSid);
            System.out.println("Dual notification: PA (" + officer.getPaName() + ") alerted for visitor " + visitor.getFullName());
        }

        return sids;
    }

    /**
     * Notify both Officer and PA when a decision is made (APPROVED, REJECTED, or MEET_PA).
     */
    public void notifyStatusChange(Visitor visitor, Officer officer, String decision) {
        String statusEmoji;
        String statusDisplay;
        String extraNote = "";

        if ("MEET_PA".equalsIgnoreCase(decision)) {
            statusEmoji = "👤";
            statusDisplay = "Meet PA – Officer Unavailable";
            extraNote = "\nNote: Officer is currently unavailable. Please meet the PA.";
        } else if ("APPROVED".equalsIgnoreCase(decision) || "ACCEPTED".equalsIgnoreCase(decision)) {
            statusEmoji = "✅";
            statusDisplay = "APPROVED";
        } else {
            statusEmoji = "❌";
            statusDisplay = "REJECTED";
        }

        String messageText = statusEmoji + " *Visitor Update*\n" +
                "Visitor: " + visitor.getFullName() + "\n" +
                "Police Station: " + safeText(visitor.getPoliceStation()) + "\n" +
                "Current Visit: " + formatOrdinal(visitor.getCurrentVisitNumber() != null ? visitor.getCurrentVisitNumber() : 1) + " Visit\n" +
                "Decision: " + statusDisplay +
                extraNote + "\n" +
                "Actioned by: " + (visitor.getHandledBy() != null ? visitor.getHandledBy() : "Officer " + officer.getName());

        // Notify Officer (Confirmation)
        sendWhatsApp(officer.getMobileNumber(), messageText);

        // Notify PA (Sync)
        if (officer.isHasPA() && officer.getPaMobileNumber() != null) {
            sendWhatsApp(officer.getPaMobileNumber(), messageText);
            System.out.println("PA notified of " + statusDisplay + " decision for visitor " + visitor.getId());
        }
    }

    /**
     * Core method to send a single WhatsApp Template message with Visit History & Police Station details.
     */
    public String sendVisitorNotification(Visitor visitor, String publicBaseUrl, String mobile) {
        int prevVisits = visitor.getPreviousVisitCount() != null ? visitor.getPreviousVisitCount() : 0;
        int currentVisit = visitor.getCurrentVisitNumber() != null ? visitor.getCurrentVisitNumber() : 1;
        String visitDateStr = (visitor.getVisitDate() != null ? visitor.getVisitDate() : LocalDate.now())
                .format(DATE_FORMATTER);
        String policeStation = safeText(visitor.getPoliceStation());
        String idLast4 = safeText(visitor.getIdProofLast4() != null ? visitor.getIdProofLast4() : visitor.getIdNumber());

        Map<String, String> variables = new HashMap<>();
        variables.put("1", visitor.getFullName());
        variables.put("2", visitor.getPurpose());
        variables.put("3", String.valueOf(visitor.getId()));
        variables.put("4", policeStation);
        variables.put("5", String.valueOf(prevVisits));
        variables.put("6", formatOrdinal(currentVisit) + " Visit");
        variables.put("7", visitDateStr);
        variables.put("8", idLast4);

        try {
            String variablesJson = objectMapper.writeValueAsString(variables);
            String cleanMobile = mobile.replaceAll("[\\s\\-\\(\\)]", "");
            String recipient = cleanMobile.startsWith("whatsapp:") ? cleanMobile : "whatsapp:" + cleanMobile;

            Message message = Message.creator(
                            new PhoneNumber(recipient),
                            new PhoneNumber(twilioConfig.getWhatsappNumber()),
                            "New Visitor Request"
                    )
                    .setContentSid(templateSid)
                    .setContentVariables(variablesJson)
                    .create();

            System.out.println("WhatsApp Template Sent to " + recipient + " | SID: " + message.getSid());
            return message.getSid();

        } catch (Exception e) {
            System.err.println("Template failed for " + mobile + ". Error: " + e.getMessage());

            String fallbackText = "🔔 *Visitor Alert*\n" +
                    "Visitor Name: " + visitor.getFullName() + "\n" +
                    "Police Station: " + policeStation + "\n" +
                    "Purpose: " + visitor.getPurpose() + "\n" +
                    "ID Proof (Last 4): " + idLast4 + "\n" +
                    "Previous Visits: " + prevVisits + "\n" +
                    "Current Visit: " + formatOrdinal(currentVisit) + " Visit\n" +
                    "Visit Date: " + visitDateStr + "\n" +
                    "Visitor ID: " + visitor.getId() + "\n" +
                    "Reply with: APPROVE, REJECT, or MEET PA";
            sendWhatsApp(mobile, fallbackText);
            return null;
        }
    }

    public void sendWhatsApp(String toMobile, String messageText) {
        if (toMobile == null || toMobile.isEmpty()) return;

        try {
            String cleanMobile = toMobile.replaceAll("[\\s\\-\\(\\)]", "");
            String finalRecipient = cleanMobile.startsWith("whatsapp:") ? cleanMobile : "whatsapp:" + cleanMobile;

            Message.creator(
                    new PhoneNumber(finalRecipient),
                    new PhoneNumber(twilioConfig.getWhatsappNumber()),
                    messageText
            ).create();
            System.out.println("Plain text message sent to: " + finalRecipient);
        } catch (Exception e) {
            System.err.println("Twilio Utility Error: " + e.getMessage());
        }
    }

    private String safeText(String val) {
        return (val != null && !val.trim().isEmpty()) ? val.trim() : "N/A";
    }

    public static String formatOrdinal(int number) {
        if (number <= 0) return "1st";
        int mod100 = number % 100;
        if (mod100 >= 11 && mod100 <= 13) {
            return number + "th";
        }
        return switch (number % 10) {
            case 1 -> number + "st";
            case 2 -> number + "nd";
            case 3 -> number + "rd";
            default -> number + "th";
        };
    }
}

package com.vms.service;

import com.vms.entity.Visitor;
import com.vms.repository.VisitorRepository;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class WhatsAppService {
    private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ofPattern("dd-MM-yyyy");
    private final VisitorRepository visitorRepository;
    private final OfficeVisitorAccess officeAccess;
    private final WhatsAppSettings settings;
    private final TwilioWhatsAppProvider twilio;

    WhatsAppService(VisitorRepository visitorRepository, OfficeVisitorAccess officeAccess,
                    WhatsAppSettings settings, TwilioWhatsAppProvider twilio) {
        this.visitorRepository = visitorRepository;
        this.officeAccess = officeAccess;
        this.settings = settings;
        this.twilio = twilio;
    }

    List<String> variables(Visitor visitor) {
        int prevVisits = visitor.getPreviousVisitCount() != null ? visitor.getPreviousVisitCount() : 0;
        int currentVisit = visitor.getCurrentVisitNumber() != null ? visitor.getCurrentVisitNumber() : 1;
        String visitDateStr = (visitor.getVisitDate() != null ? visitor.getVisitDate() : LocalDate.now())
                .format(DATE_FORMATTER);
        String policeStation = safeText(visitor.getPoliceStation());
        String idLast4 = safeText(visitor.getIdProofLast4() != null ? visitor.getIdProofLast4() : visitor.getIdNumber());
        String lastVisitDateStr = getLastVisitDate(visitor);

        return List.of(safeText(visitor.getFullName()), safeText(visitor.getPurpose()),
                String.valueOf(visitor.getId()), policeStation, String.valueOf(prevVisits),
                formatOrdinal(currentVisit) + " Visit", visitDateStr, idLast4, lastVisitDateStr);
    }

    public void sendWhatsApp(String mobile, String text) {
        if (mobile == null || settings.mock() || !twilio.configured() || !settings.current().enabled()) return;
        try {
            twilio.reply(mobile, text);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (Exception ex) {
            // Callback acknowledgements are best effort.
        }
    }

    private String getLastVisitDate(Visitor currentVisitor) {
        if (officeAccess.enabled() && currentVisitor.getId() != null) {
            return officeAccess.lastPriorVisit(currentVisitor.getId()).map(DATE_FORMATTER::format).orElse("First Visit");
        }
        if (currentVisitor.getMobileNumber() == null) return "First Visit";
        List<Visitor> pastVisits = visitorRepository.findByMobileNumberOrderByCheckInTimeDesc(currentVisitor.getMobileNumber());
        for (Visitor v : pastVisits) {
            if (currentVisitor.getId() != null && currentVisitor.getId().equals(v.getId())) {
                continue;
            }
            if (v.getVisitDate() != null) {
                return v.getVisitDate().format(DATE_FORMATTER);
            }
            if (v.getCheckInTime() != null) {
                return v.getCheckInTime().toLocalDate().format(DATE_FORMATTER);
            }
        }
        return "First Visit";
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

package com.vms.controller;

import com.vms.entity.Visitor;
import com.vms.enums.VisitorStatus;
import com.vms.repository.VisitorRepository;
import com.vms.service.OfficeVisitorAccess;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Optional;

@RestController
@RequestMapping("/api/visitors/action") // Fixed to match your template's action URL
public class WhatsAppController {

    @Autowired
    private VisitorRepository visitorRepo;

    /**
     * Endpoint triggered by the "APPROVE" button in WhatsApp.
     */
    @GetMapping("/approve/{id}")
    public String approveVisitor(@PathVariable Long id) {
        return updateStatus(id, VisitorStatus.APPROVED, "#16a34a", "✅ Approved");
    }

    /**
     * Endpoint triggered by the "REJECT" button in WhatsApp.
     */
    @GetMapping("/reject/{id}")
    public String rejectVisitor(@PathVariable Long id) {
        return updateStatus(id, VisitorStatus.REJECTED, "#dc2626", "❌ Rejected");
    }

    @Autowired
    private OfficeVisitorAccess officeAccess;
    @Autowired
    private org.springframework.jdbc.core.simple.JdbcClient jdbc;

    private String updateStatus(Long id, VisitorStatus status, String color, String title) {
        if (officeAccess.enabled()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Use the reply buttons in the WhatsApp conversation");
        }
        // --- HEARTBEAT LOGIC START ---
        // If ID is 0, it's a System Sync message. Just show success to reset Sandbox timer.
        if (id == 0) {
            System.out.println("🔄 [HEARTBEAT] Officer synced connection. Status: " + status);
            return "<html><head><meta name='viewport' content='width=device-width, initial-scale=1.0'></head>" +
                    "<body style='text-align:center; font-family:sans-serif; padding:50px 20px; background-color:#f8fafc;'>" +
                    "<div style='display:inline-block; padding:40px; background:white; border-radius:24px; box-shadow:0 20px 25px -5px rgba(0,0,0,0.1); max-width:400px; width:100%;'>" +
                    "<h1 style='color:#0284c7; font-size:32px; margin-bottom:10px;'>✅ Sync Successful</h1>" +
                    "<p style='font-size:18px; color:#334155; margin-bottom:5px;'><b>Connection Verified</b></p>" +
                    "<p style='font-size:14px; color:#64748b;'>Your WhatsApp is now synced with the Kiosk for the next 24-72 hours.</p>" +
                    "<div style='margin-top:30px; padding-top:20px; border-top:1px solid #f1f5f9;'>" +
                    "<p style='color:#94a3b8; font-size:12px;'>VMS SYSTEM HEARTBEAT</p>" +
                    "</div></div>" +
                    "</body></html>";
        }
        // --- HEARTBEAT LOGIC END ---

        Optional<Visitor> visitorOpt = visitorRepo.findById(id);
        if (visitorOpt.isPresent()) {
            Visitor visitor = visitorOpt.get();
            if (visitor.getCheckOutTime() != null || visitor.getStatus() == VisitorStatus.COMPLETED
                    || visitor.getStatus() == VisitorStatus.CHECKED_OUT) {
                return "<p>This visitor has already checked out.</p>";
            }
            int decided = jdbc.sql("""
                    UPDATE visitors SET status = :status, officer_decision = :status, handled_by = 'OFFICER'
                    WHERE id = :id AND status = 'PENDING' AND check_out_time IS NULL
                    """).param("id", id).param("status", status.name()).update();
            if (decided == 0) return "<p>This visit is already resolved.</p>";

            // Returns a clean, professional response page for the officer's mobile browser
            return "<html><head><meta name='viewport' content='width=device-width, initial-scale=1.0'></head>" +
                    "<body style='text-align:center; font-family:sans-serif; padding:50px 20px; background-color:#f8fafc;'>" +
                    "<div style='display:inline-block; padding:40px; background:white; border-radius:24px; box-shadow:0 20px 25px -5px rgba(0,0,0,0.1); max-width:400px; width:100%;'>" +
                    "<h1 style='color:" + color + "; font-size:32px; margin-bottom:10px;'>" + title + "</h1>" +
                    "<p style='font-size:18px; color:#334155; margin-bottom:5px;'>Visitor: <b>"
                    + org.springframework.web.util.HtmlUtils.htmlEscape(visitor.getFullName()) + "</b></p>" +
                    "<p style='font-size:14px; color:#64748b;'>The Kiosk Dashboard has been updated.</p>" +
                    "<div style='margin-top:30px; padding-top:20px; border-top:1px solid #f1f5f9;'>" +
                    "<p style='color:#94a3b8; font-size:12px;'>VMS SECURE SYSTEM</p>" +
                    "</div></div>" +
                    "<script>setTimeout(() => { window.close(); }, 5000);</script>" +
                    "</body></html>";
        }
        return "<html><body><h1>Error: Visitor not found.</h1></body></html>";
    }
}

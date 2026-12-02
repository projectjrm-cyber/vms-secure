package com.vms.service;

import com.vms.entity.Officer;
import com.vms.entity.Visitor;
import com.vms.repository.OfficerRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import java.util.Map;

@Service
public class VisitorService {

    @Autowired
    private WhatsAppService whatsappService;

    @Autowired
    private OfficerRepository officerRepository;

    @Value("${vms.links.public-base-url}")
    private String publicUrl;

    /**
     * Constructs the message and sends it to the specific officer selected.
     * Updated to handle Personal Assistant (PA) notifications if configured.
     */
    public void sendApprovalRequest(Visitor visitor) {

        // 1. Fetch the specific officer from the DB based on the visitor's contact person
        Officer officer = officerRepository.findByName(visitor.getContactPerson());

        if (officer != null) {
            // 2. Use the dual notification logic from WhatsAppService
            // Pass 'visitor', 'officer', and 'publicUrl' to match the updated method signature
            Map<String, String> sids = whatsappService.notifyOfficerAndPA(visitor, officer, publicUrl);

            if (sids != null && !sids.isEmpty()) {
                System.out.println("Approval request(s) sent for visitor: " + visitor.getFullName());
                sids.forEach((recipient, sid) ->
                        System.out.println("Sent to " + recipient + " | SID: " + sid)
                );
            } else {
                System.err.println("Failed to send any WhatsApp notifications. Check mobile numbers for Officer: " + officer.getName());
            }

        } else {
            // Fallback: log the error if the officer isn't found
            System.err.println("Cannot send WhatsApp: Officer '" + visitor.getContactPerson() + "' not found in DB.");
        }
    }
}
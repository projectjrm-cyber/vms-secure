package com.vms.service;

import com.vms.entity.Officer;
import com.vms.entity.Visitor;
import com.vms.repository.OfficerRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;

import java.util.List;


public class KeepAliveScheduler {

    @Autowired
    private OfficerRepository officerRepository;

    @Autowired
    private WhatsAppService whatsappService;

    @Value("${vms.links.public-base-url}")
    private String publicUrl;

    /**
     * SYSTEM STARTUP SYNC
     * Now waits 30 minutes (1,800,000 ms) to ensure the Docker network,
     * MySQL database, and Ngrok tunnel are completely in sync.
     */
    public void onStartupSync() {
        new Thread(() -> {
            try {
                // 30 Minutes delay as requested (30 * 60 * 1000)
                System.out.println("VMS System Started. Waiting 30 minutes for total system synchronization...");
                Thread.sleep(1800000);

                System.out.println("VMS Stabilization complete. Dispatching Startup Heartbeat Sync.");
                sendDailyHeartbeat();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                System.err.println("Startup sync interrupted: " + e.getMessage());
            }
        }).start();
    }

    /**
     * DAILY SCHEDULED SYNC
     * Sends a connection sync request every morning at 11:00 AM.
     */
    public void sendDailyHeartbeat() {
        try {
            List<Officer> officers = officerRepository.findAll();
            if (officers.isEmpty()) {
                System.out.println("No officers found in database. Skipping Heartbeat.");
                return;
            }

            for (Officer officer : officers) {
                if (officer.getMobileNumber() != null) {
                    Visitor systemCheck = new Visitor();
                    systemCheck.setFullName("SYSTEM SYNC");
                    systemCheck.setPurpose("Connection Refresh");
                    systemCheck.setId(0L); // Special ID for Heartbeat handling

                    whatsappService.sendVisitorNotification(systemCheck, publicUrl, officer.getMobileNumber());
                    System.out.println("Heartbeat Pulse sent to: " + officer.getName());
                }
            }
        } catch (Exception e) {
            System.err.println("Error during Heartbeat Sync: " + e.getMessage());
        }
    }
}
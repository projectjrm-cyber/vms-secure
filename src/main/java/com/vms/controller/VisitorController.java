package com.vms.controller;

import com.vms.dto.DashboardSummaryDTO;
import com.vms.entity.Officer;
import com.vms.entity.Visitor;
import com.vms.enums.VisitorStatus;
import com.vms.repository.OfficerRepository;
import com.vms.repository.VisitorRepository;
import com.vms.service.WhatsAppService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.core.io.UrlResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/visitors")
public class VisitorController {

    @Value("${file.upload-dir:E:/visitor-data}")
    private String uploadDir;

    @Autowired
    private VisitorRepository visitorRepository;

    @Autowired
    private OfficerRepository officerRepository;

    @Autowired
    private WhatsAppService whatsAppService;

    @Value("${vms.public-url}")
    private String publicBaseUrl;

    @PostMapping(value = "/entry", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<?> createVisitor(
            @ModelAttribute Visitor visitor,
            @RequestParam("contactPerson") String contactPerson,
            @RequestParam("idType") String idType,
            @RequestParam(value = "idProofLast4", required = false) String idProofLast4,
            @RequestParam(value = "idNumber", required = false) String idNumber,
            @RequestParam("policeStation") String policeStation,
            @RequestParam("photo") MultipartFile photo,
            @RequestParam(value = "idProof", required = false) MultipartFile idProof) throws IOException {

        // 1. Validate ID Proof Last 4 Digits (Strictly 4 numeric digits)
        String resolvedLast4 = (idProofLast4 != null && !idProofLast4.isBlank())
                ? idProofLast4.trim()
                : (idNumber != null ? idNumber.trim() : "");

        if (!resolvedLast4.matches("^\\d{4}$")) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "ID proof must be exactly 4 numeric digits."));
        }

        // 2. Validate Police Station
        String cleanPoliceStation = policeStation != null ? policeStation.trim() : "";
        if (cleanPoliceStation.isEmpty()) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "Police Station is required."));
        }

        // 3. Normalize Mobile Number & Calculate Historical Visit Counts from DB
        String cleanMobile = visitor.getMobileNumber() != null ? visitor.getMobileNumber().trim() : "";
        visitor.setMobileNumber(cleanMobile);

        long priorVisits = cleanMobile.isEmpty() ? 0L : visitorRepository.countVisitsByMobileNumber(cleanMobile);
        int previousVisitCount = (int) priorVisits;
        int currentVisitNumber = previousVisitCount + 1;
        int totalVisitCount = currentVisitNumber;

        Path photoDir = Paths.get(uploadDir, "photos");
        Path idProofDir = Paths.get(uploadDir, "idproofs");
        if (!Files.exists(photoDir)) Files.createDirectories(photoDir);
        if (!Files.exists(idProofDir)) Files.createDirectories(idProofDir);

        visitor.setContactPerson(contactPerson);
        visitor.setIdType(idType);
        visitor.setIdProofLast4(resolvedLast4);
        visitor.setIdNumber(resolvedLast4); // Keep synced with legacy column without storing full ID
        visitor.setPoliceStation(cleanPoliceStation);

        visitor.setPreviousVisitCount(previousVisitCount);
        visitor.setCurrentVisitNumber(currentVisitNumber);
        visitor.setTotalVisitCount(totalVisitCount);
        visitor.setVisitDate(LocalDate.now());

        String photoFilename = System.currentTimeMillis() + "_photo.jpg";
        photo.transferTo(photoDir.resolve(photoFilename).toFile());
        visitor.setPhotoPath("photos/" + photoFilename);

        if (idProof != null && !idProof.isEmpty()) {
            String idFilename = System.currentTimeMillis() + "_id.jpg";
            idProof.transferTo(idProofDir.resolve(idFilename).toFile());
            visitor.setIdProofPath("idproofs/" + idFilename);
        }

        visitor.setCheckInTime(LocalDateTime.now());
        visitor.setStatus(VisitorStatus.PENDING);
        visitor.setOfficerDecision("PENDING");

        Visitor savedVisitor = visitorRepository.save(visitor);

        try {
            Officer officer = officerRepository.findByName(contactPerson);
            if (officer != null) {
                Map<String, String> sids = whatsAppService.notifyOfficerAndPA(savedVisitor, officer, publicBaseUrl);

                if (sids != null && !sids.isEmpty()) {
                    String primarySid = sids.getOrDefault("OFFICER", sids.get("PA"));
                    savedVisitor.setWhatsappMessageSid(primarySid);
                    visitorRepository.save(savedVisitor);
                }
            }
        } catch (Exception e) {
            System.err.println("WhatsApp notification failed: " + e.getMessage());
        }

        return ResponseEntity.ok(savedVisitor);
    }

    /**
     * Lookup previous visits and visit history for a visitor by mobile number.
     */
    @GetMapping("/history")
    public ResponseEntity<Map<String, Object>> getVisitorHistory(@RequestParam("mobileNumber") String mobileNumber) {
        String cleanMobile = mobileNumber != null ? mobileNumber.trim() : "";
        List<Visitor> history = cleanMobile.isEmpty()
                ? List.of()
                : visitorRepository.findByMobileNumberOrderByCheckInTimeDesc(cleanMobile);

        int previousVisitCount = history.size();
        int nextVisitNumber = previousVisitCount + 1;

        Map<String, Object> response = new HashMap<>();
        response.put("mobileNumber", cleanMobile);
        response.put("previousVisitCount", previousVisitCount);
        response.put("currentVisitNumber", nextVisitNumber);
        response.put("totalVisitCount", previousVisitCount);
        response.put("lastKnownName", history.isEmpty() ? null : history.get(0).getFullName());
        response.put("lastPoliceStation", history.isEmpty() ? null : history.get(0).getPoliceStation());
        response.put("visits", history);

        return ResponseEntity.ok(response);
    }

    /**
     * Responder Logic (Supports Accept, Reject, and Meet PA).
     */
    @GetMapping("/respond")
    public ResponseEntity<String> handleVisitorResponse(
            @RequestParam Long visitorId,
            @RequestParam String action,
            @RequestParam(required = false) String responderType) {

        Visitor visitor = visitorRepository.findById(visitorId)
                .orElseThrow(() -> new RuntimeException("Visitor not found"));

        // 1. Check if already finalized or actioned
        if (visitor.getStatus() != VisitorStatus.PENDING || "MEET_PA".equalsIgnoreCase(visitor.getOfficerDecision())) {
            String currentDecision = visitor.getOfficerDecision() != null ? visitor.getOfficerDecision() : visitor.getStatus().toString();
            return ResponseEntity.ok()
                    .contentType(MediaType.TEXT_HTML)
                    .body("<html><body style='font-family:sans-serif; text-align:center; padding:50px;'>" +
                            "<h2>Action Already Taken</h2>" +
                            "<p>This request for <b>" + visitor.getFullName() + "</b> was already marked as <b>" +
                            currentDecision + "</b>.</p>" +
                            "</body></html>");
        }

        // 2. Update decision & status without conflating MEET_PA with APPROVED/REJECTED
        String decisionLabel;
        if (action.equalsIgnoreCase("meet_pa") || action.equalsIgnoreCase("meetpa")) {
            visitor.setOfficerDecision("MEET_PA");
            // Keep status PENDING so it is not treated as APPROVED or REJECTED
            visitor.setStatus(VisitorStatus.PENDING);
            decisionLabel = "MEET PA – OFFICER UNAVAILABLE";
        } else if (action.equalsIgnoreCase("accept") || action.equalsIgnoreCase("approve")) {
            visitor.setStatus(VisitorStatus.APPROVED);
            visitor.setOfficerDecision("APPROVED");
            decisionLabel = "APPROVED";
        } else {
            visitor.setStatus(VisitorStatus.REJECTED);
            visitor.setOfficerDecision("REJECTED");
            decisionLabel = "REJECTED";
        }

        visitor.setHandledBy(responderType != null ? responderType : "Mobile Link");
        visitorRepository.save(visitor);

        // 3. Trigger WhatsApp status sync
        try {
            String contactPersonName = visitor.getContactPerson() != null ? visitor.getContactPerson().trim() : "";
            Officer officer = officerRepository.findByName(contactPersonName);

            if (officer != null) {
                System.out.println("LOG: Sending status change (" + decisionLabel + ") for Officer: " + officer.getName());
                whatsAppService.notifyStatusChange(visitor, officer, visitor.getOfficerDecision());
            } else {
                System.err.println("CRITICAL: Notification failed! No Officer found matching name: [" + contactPersonName + "]");
            }
        } catch (Exception e) {
            System.err.println("Status update notification error: " + e.getMessage());
            e.printStackTrace();
        }

        return ResponseEntity.ok()
                .contentType(MediaType.TEXT_HTML)
                .body("" +
                        "" +
                        "Success!" +
                        "Visitor " + visitor.getFullName() + " has been marked as " + decisionLabel + "." +
                        "");
    }
    @GetMapping("/photo/{id}")
    public ResponseEntity getVisitorPhoto(@PathVariable Long id) {
        try {
            Visitor visitor = visitorRepository.findById(id)
                    .orElseThrow(() -> new RuntimeException("Visitor not found"));
            Path filePath = Paths.get(uploadDir).resolve(visitor.getPhotoPath()).normalize();
            Resource resource = new UrlResource(filePath.toUri());
            if (resource.exists() && resource.isReadable()) {
                return ResponseEntity.ok()
                        .header(HttpHeaders.CONTENT_TYPE, MediaType.IMAGE_JPEG_VALUE)
                        .body(resource);
            }
            return ResponseEntity.notFound().build();
        } catch (Exception e) {
            return ResponseEntity.internalServerError().build();
        }
    }
    @GetMapping
    public ResponseEntity<List> getAllVisitors() {
        return ResponseEntity.ok(visitorRepository.findAllByOrderByCheckInTimeDesc());
    }
    @GetMapping("/today-summary")
    public ResponseEntity getSummary() {
        DashboardSummaryDTO dto = new DashboardSummaryDTO();
        dto.setTotalVisitors(visitorRepository.count());
        dto.setPending(visitorRepository.countByStatus(VisitorStatus.PENDING));
        dto.setApproved(visitorRepository.countByStatus(VisitorStatus.APPROVED));
        dto.setRejected(visitorRepository.countByStatus(VisitorStatus.REJECTED));
        dto.setCheckedOut(visitorRepository.countByStatus(VisitorStatus.COMPLETED));
        dto.setMeetPa(visitorRepository.countByOfficerDecision("MEET_PA"));
        return ResponseEntity.ok(dto);
    }
    @GetMapping("/{id}")
    public ResponseEntity getVisitorById(@PathVariable("id") Long id) {
        if (id == null) {
            return ResponseEntity.badRequest().build();
        }
        return visitorRepository.findById(id)
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.notFound().build());
    }
    @PutMapping("/checkout/{id}")
    public ResponseEntity<?> checkOutVisitor(@PathVariable Long id) {
        return visitorRepository.findById(id).map(visitor -> {
            visitor.setStatus(VisitorStatus.COMPLETED);
            visitor.setCheckOutTime(LocalDateTime.now());
            visitorRepository.save(visitor);
            return ResponseEntity.ok().build();
        }).orElse(ResponseEntity.notFound().build());
    }
}
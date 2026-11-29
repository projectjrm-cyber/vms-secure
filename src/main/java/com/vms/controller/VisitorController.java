
package com.vms.controller;

import com.vms.entity.Officer;
import com.vms.entity.Visitor;
import com.vms.enums.VisitorStatus;
import com.vms.repository.OfficerRepository;
import com.vms.repository.VisitorRepository;
import com.vms.service.DailyVisitorCheckout;
import com.vms.service.WhatsAppService;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/visitors")
public class VisitorController {

    private static final DateTimeFormatter DATE_FORMATTER =
            DateTimeFormatter.ofPattern("dd-MM-yyyy");

    @Autowired
    private VisitorRepository visitorRepository;

    @Autowired
    private OfficerRepository officerRepository;

    @Autowired
    private WhatsAppService whatsAppService;

    @Value("${vms.public-url:http://localhost:8080}")
    private String publicBaseUrl;


    // ==========================================
    // NORMALIZE MOBILE NUMBER
    // ==========================================

    private String normalizeMobile(String raw) {

        if (raw == null) {
            return "";
        }

        String digits = raw.replaceAll("\\D", "");

        if (digits.length() == 10) {
            return "+91" + digits;
        }

        if (digits.length() == 12 && digits.startsWith("91")) {
            return "+" + digits;
        }

        return raw.trim();
    }


    // ==========================================
    // EXTRACT LAST 10 DIGITS
    // ==========================================

    private String extractLast10(String raw) {

        if (raw == null) {
            return "";
        }

        String digits = raw.replaceAll("\\D", "");

        return digits.length() >= 10
                ? digits.substring(digits.length() - 10)
                : digits;
    }


    // ==========================================
    // REGISTER VISITOR
    // ==========================================

    @PostMapping("/entry")
    public ResponseEntity<?> registerVisitor(

            @RequestParam("fullName") String fullName,
            @RequestParam("mobileNumber") String mobileNumber,
            @RequestParam("policeStation") String policeStation,
            @RequestParam("contactPerson") String contactPerson,
            @RequestParam("purpose") String purpose,
            @RequestParam("idType") String idType,
            @RequestParam("idProofLast4") String idProofLast4,
            @RequestParam("photo") MultipartFile photo,
            @RequestParam(value = "idProof", required = false) MultipartFile idProof,
            @SessionAttribute(name = AuthController.STAFF_NAME_SESSION_ATTRIBUTE, required = false)
            String loggedBy) {
        if (loggedBy == null || loggedBy.isBlank()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "Your session has expired. Sign in again before registering a visitor."));
        }

        try {

            // --------------------------------------
            // VALIDATE MANDATORY FIELDS
            // --------------------------------------

            if (fullName == null || fullName.trim().isEmpty()) {
                return ResponseEntity.badRequest()
                        .body(Map.of("error", "Visitor name is required"));
            }

            if (mobileNumber == null || mobileNumber.trim().isEmpty()) {
                return ResponseEntity.badRequest()
                        .body(Map.of("error", "Mobile number is required"));
            }

            if (policeStation == null || policeStation.trim().isEmpty()) {
                return ResponseEntity.badRequest()
                        .body(Map.of("error", "Police station is required"));
            }

            if (contactPerson == null || contactPerson.trim().isEmpty()) {
                return ResponseEntity.badRequest()
                        .body(Map.of("error", "Contact person is required"));
            }

            if (purpose == null || purpose.trim().isEmpty()) {
                return ResponseEntity.badRequest()
                        .body(Map.of("error", "Purpose is required"));
            }

            if (idType == null || idType.trim().isEmpty()) {
                return ResponseEntity.badRequest()
                        .body(Map.of("error", "ID type is required"));
            }

            // --------------------------------------
            // NORMALIZE MOBILE NUMBER
            // --------------------------------------

            String cleanMobile = normalizeMobile(mobileNumber);

            if (cleanMobile.isEmpty()) {
                return ResponseEntity.badRequest()
                        .body(Map.of("error", "Valid mobile number is required"));
            }

            // --------------------------------------
            // VALIDATE ID LAST FOUR DIGITS
            // --------------------------------------

            String cleanLast4 = idProofLast4 != null
                    ? idProofLast4.trim()
                    : "";

            if (!cleanLast4.matches("^\\d{4}$")) {
                return ResponseEntity.badRequest()
                        .body(Map.of(
                                "error",
                                "ID Proof Last 4 Digits must be exactly 4 numeric digits"
                        ));
            }

            // --------------------------------------
            // VALIDATE UPLOADED FILES
            // --------------------------------------

            if (photo == null || photo.isEmpty()) {
                return ResponseEntity.badRequest()
                        .body(Map.of("error", "Visitor photo is required"));
            }

            String photoType = photo.getContentType();
            boolean hasIdProof = idProof != null && !idProof.isEmpty();
            String idProofType = hasIdProof ? idProof.getContentType() : null;

            if (photoType == null || !photoType.startsWith("image/")) {
                return ResponseEntity.badRequest()
                        .body(Map.of("error", "Please upload a valid visitor image"));
            }

            if (hasIdProof && (idProofType == null ||
                    !(idProofType.startsWith("image/") ||
                            idProofType.equalsIgnoreCase("application/pdf")))) {

                return ResponseEntity.badRequest()
                        .body(Map.of("error", "ID proof must be an image or PDF"));
            }

            // --------------------------------------
            // CALCULATE VISIT HISTORY
            // --------------------------------------

            long priorVisits =
                    visitorRepository.countByMobileNumber(cleanMobile);

            int previousVisitCount = (int) priorVisits;

            int currentVisitNumber = previousVisitCount + 1;

            // --------------------------------------
            // CREATE VISITOR
            // --------------------------------------

            Visitor visitor = new Visitor();

            visitor.setFullName(fullName.trim());
            visitor.setLoggedBy(loggedBy);
            visitor.setMobileNumber(cleanMobile);

            visitor.setPoliceStation(policeStation.trim());
            visitor.setContactPerson(contactPerson.trim());
            visitor.setPurpose(purpose.trim());

            visitor.setIdType(idType.trim());
            visitor.setIdProofLast4(cleanLast4);

            // --------------------------------------
            // STORE FILES DIRECTLY IN POSTGRESQL
            // --------------------------------------

            visitor.setPhotoData(photo.getBytes());
            visitor.setPhotoContentType(photoType);
            if (hasIdProof) {
                visitor.setIdProofData(idProof.getBytes());
                visitor.setIdProofContentType(idProofType);
            }

            // No filesystem storage

            visitor.setPhotoPath(null);
            visitor.setIdProofPath(null);

            // --------------------------------------
            // VISIT DETAILS
            // --------------------------------------

            visitor.setStatus(VisitorStatus.PENDING);

            LocalDateTime checkIn = LocalDateTime.now(DailyVisitorCheckout.ZONE_ID);
            visitor.setCheckInTime(checkIn);
            visitor.setVisitDate(checkIn.toLocalDate());

            visitor.setPreviousVisitCount(previousVisitCount);
            visitor.setCurrentVisitNumber(currentVisitNumber);
            visitor.setTotalVisitCount(currentVisitNumber);

            // --------------------------------------
            // SAVE VISITOR
            // --------------------------------------

            Visitor savedVisitor = visitorRepository.save(visitor);

            // --------------------------------------
            // NOTIFY OFFICER AND PA THROUGH WHATSAPP
            // --------------------------------------

            Officer officer =
                    officerRepository.findByName(contactPerson.trim());

            if (officer != null) {

                Map<String, String> sids =
                        whatsAppService.notifyOfficerAndPA(
                                savedVisitor,
                                officer,
                                publicBaseUrl
                        );

                if (sids != null) {

                    if (sids.containsKey("OFFICER")) {

                        savedVisitor.setWhatsappMessageSid(
                                sids.get("OFFICER")
                        );
                    }

                    if (sids.containsKey("PA")) {

                        savedVisitor.setPaWhatsappMessageSid(
                                sids.get("PA")
                        );
                    }

                    visitorRepository.save(savedVisitor);
                }
            }

            return ResponseEntity.ok(savedVisitor);

        } catch (IOException e) {

            return ResponseEntity.internalServerError()
                    .body(Map.of(
                            "error",
                            "File processing failed: " + e.getMessage()
                    ));

        } catch (Exception e) {

            e.printStackTrace();

            return ResponseEntity.internalServerError()
                    .body(Map.of(
                            "error",
                            "Entry failed: " + e.getMessage()
                    ));
        }
    }


    // ==========================================
    // GET ALL VISITORS
    // ==========================================

    @GetMapping
    public List<Visitor> getAllVisitors() {

        return visitorRepository.findAllByOrderByIdDesc();
    }


    // ==========================================
    // GET VISITOR BY ID
    // ==========================================

    @GetMapping("/{id}")
    public ResponseEntity<?> getVisitorById(
            @PathVariable Long id) {

        return visitorRepository.findById(id)
                .map(visitor -> {

                    List<Visitor> allForMobile =
                            visitor.getMobileNumber() != null
                                    ? visitorRepository
                                    .findByMobileNumberOrderByCheckInTimeDesc(
                                            visitor.getMobileNumber())
                                    : List.of();

                    String lastVisitDate =
                            resolveLastVisitDate(
                                    allForMobile,
                                    visitor.getId()
                            );

                    Map<String, Object> payload = new HashMap<>();

                    payload.put("id", visitor.getId());

                    payload.put("fullName", visitor.getFullName());
                    payload.put("mobileNumber", visitor.getMobileNumber());

                    payload.put("policeStation", visitor.getPoliceStation());
                    String contactPerson = visitor.getContactPerson();
                    payload.put("contactPerson", contactPerson);
                    if (contactPerson != null) {
                        Officer officer = officerRepository.findByName(contactPerson);
                        if (officer != null) {
                            payload.put("officerPassName", officer.getPassName());
                            payload.put("officerDepartment", officer.getDepartment());
                        }
                    }
                    payload.put("purpose", visitor.getPurpose());

                    payload.put("idType", visitor.getIdType());
                    payload.put("idProofLast4", visitor.getIdProofLast4());
                    payload.put("idNumber", visitor.getIdNumber());

                    payload.put("status", visitor.getStatus());
                    payload.put("officerDecision", visitor.getOfficerDecision());

                    payload.put("checkInTime", visitor.getCheckInTime());
                    payload.put("loggedBy", visitor.getLoggedBy());

                    payload.put(
                            "previousVisitCount",
                            visitor.getPreviousVisitCount()
                    );

                    payload.put(
                            "currentVisitNumber",
                            visitor.getCurrentVisitNumber()
                    );

                    payload.put("lastVisitDate", lastVisitDate);

                    return ResponseEntity.ok(payload);
                })
                .orElse(ResponseEntity.notFound().build());
    }


    // ==========================================
    // VISITOR HISTORY
    // ==========================================

    @GetMapping("/history")
    public ResponseEntity<Map<String, Object>> getVisitorHistory(
            @RequestParam("mobileNumber") String mobileNumber) {

        String cleanMobile = normalizeMobile(mobileNumber);

        List<Visitor> visits =
                visitorRepository
                        .findByMobileNumberOrderByCheckInTimeDesc(cleanMobile);

        int previousVisitCount = visits.size();

        int currentVisitNumber = previousVisitCount + 1;

        String lastKnownName =
                visits.isEmpty()
                        ? ""
                        : visits.get(0).getFullName();

        String lastPoliceStation =
                visits.isEmpty()
                        ? ""
                        : visits.get(0).getPoliceStation();

        String lastVisitDate =
                resolveLastVisitDate(visits, null);

        Map<String, Object> response = new HashMap<>();

        response.put("mobileNumber", cleanMobile);

        response.put("previousVisitCount", previousVisitCount);
        response.put("currentVisitNumber", currentVisitNumber);
        response.put("totalVisitCount", previousVisitCount);

        response.put("lastKnownName", lastKnownName);
        response.put("lastPoliceStation", lastPoliceStation);
        response.put("lastVisitDate", lastVisitDate);

        response.put("visits", visits);

        return ResponseEntity.ok(response);
    }


    // ==========================================
    // RESOLVE LAST VISIT DATE
    // ==========================================

    private String resolveLastVisitDate(
            List<Visitor> visits,
            Long excludeVisitorId) {

        for (Visitor v : visits) {

            if (excludeVisitorId != null &&
                    excludeVisitorId.equals(v.getId())) {

                continue;
            }

            if (v.getVisitDate() != null) {

                return v.getVisitDate().format(DATE_FORMATTER);
            }

            if (v.getCheckInTime() != null) {

                return v.getCheckInTime()
                        .toLocalDate()
                        .format(DATE_FORMATTER);
            }
        }

        return "First Visit";
    }


    // ==========================================
    // CHECKOUT VISITOR
    // ==========================================

    @PutMapping("/checkout/{id}")
    public ResponseEntity<?> checkOutVisitor(
            @PathVariable Long id) {

        return visitorRepository.findById(id)
                .map(visitor -> {

                    if (visitor.getCheckOutTime() != null) {
                        return ResponseEntity.ok(visitor);
                    }

                    visitor.setStatus(VisitorStatus.COMPLETED);

                    visitor.setCheckOutTime(LocalDateTime.now(DailyVisitorCheckout.ZONE_ID));

                    visitorRepository.save(visitor);

                    return ResponseEntity.ok(visitor);
                })
                .orElse(ResponseEntity.notFound().build());
    }


    // ==========================================
    // GET VISITOR PHOTO FROM POSTGRESQL
    // ==========================================

    @GetMapping("/photo/{id}")
    public ResponseEntity<byte[]> getVisitorPhoto(
            @PathVariable Long id) {

        return visitorRepository.findById(id)
                .<ResponseEntity<byte[]>>map(visitor -> {

                    byte[] imageData = visitor.getPhotoData();

                    if (imageData != null && imageData.length > 0) {

                        MediaType contentType = resolveContentType(
                                visitor.getPhotoContentType(),
                                MediaType.IMAGE_JPEG
                        );

                        return ResponseEntity.ok()
                                .contentType(contentType)
                                .body(imageData);
                    }

                    return ResponseEntity.notFound().build();
                })
                .orElseGet(() -> ResponseEntity.notFound().build());
    }


    // ==========================================
    // GET ID PROOF FROM POSTGRESQL
    // ==========================================

    @GetMapping("/id-proof/{id}")
    public ResponseEntity<byte[]> getVisitorIdProof(
            @PathVariable Long id) {

        return visitorRepository.findById(id)
                .<ResponseEntity<byte[]>>map(visitor -> {

                    byte[] proofData = visitor.getIdProofData();

                    if (proofData != null && proofData.length > 0) {

                        MediaType contentType = resolveContentType(
                                visitor.getIdProofContentType(),
                                MediaType.APPLICATION_OCTET_STREAM
                        );

                        return ResponseEntity.ok()
                                .contentType(contentType)
                                .body(proofData);
                    }

                    return ResponseEntity.notFound().build();
                })
                .orElseGet(() -> ResponseEntity.notFound().build());
    }


    // ==========================================
    // CLEAR ALL VISITORS - ADMIN ONLY
    // ==========================================

    @DeleteMapping("/clear")
    public ResponseEntity<?> clearAllVisitors(
            @RequestHeader(
                    value = "X-User-Role",
                    required = false
            ) String role) {

        if (!"ADMIN".equalsIgnoreCase(role)) {

            return ResponseEntity.status(403)
                    .body(Map.of(
                            "error",
                            "Only ADMIN can clear the dashboard"
                    ));
        }

        visitorRepository.deleteAll();

        return ResponseEntity.ok(
                Map.of(
                        "message",
                        "All visitor records cleared"
                )
        );
    }


    // ==========================================
    // CONTENT TYPE HELPER
    // ==========================================

    private MediaType resolveContentType(
            String contentType,
            MediaType fallback) {

        try {

            if (contentType != null && !contentType.isBlank()) {

                return MediaType.parseMediaType(contentType);
            }

        } catch (Exception ignored) {

            // Use fallback
        }

        return fallback;
    }

}

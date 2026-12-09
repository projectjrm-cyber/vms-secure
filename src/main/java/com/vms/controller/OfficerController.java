package com.vms.controller;

import com.vms.entity.Officer;
import com.vms.service.OfficeVisitorAccess;
import jakarta.servlet.http.HttpServletRequest;
import com.vms.repository.OfficerRepository;
import com.vms.repository.VisitorRepository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/officers")
public class OfficerController {

    @Autowired
    private OfficerRepository officerRepository;

    @Autowired
    private VisitorRepository visitorRepository;

    @Autowired
    private OfficeVisitorAccess officeAccess;

    @Autowired
    private org.springframework.jdbc.core.simple.JdbcClient jdbc;

    @org.springframework.beans.factory.annotation.Value("${vms.release.reference-root:}")
    private String referenceRoot;

    @Transactional
    @PostMapping("/add")
    public ResponseEntity<?> addOfficer(@RequestBody Officer officer) {
        try {
            if (officer.getName() == null || officer.getName().isBlank()
                    || officer.getName().length() > 255) return ResponseEntity.badRequest().body("Enter a valid officer name.");
            officer.setId(null);
            officer.setEmployeeId(clean(officer.getEmployeeId()));
            officer.setName(officer.getName().trim());
            officer.setMobileNumber(officer.getMobileNumber() == null ? "" : officer.getMobileNumber().trim());
            if (!referenceRoot.isBlank()) {
                jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(lower(:name), 637260))")
                        .param("name", officer.getName()).query((rs, row) -> true).single();
                if (officerRepository.existsByNameIgnoreCaseAndMobileNumber(officer.getName(), officer.getMobileNumber())) {
                    return ResponseEntity.status(HttpStatus.CONFLICT).body("This officer profile already exists. Open it with Edit.");
                }
            }
            return ResponseEntity.ok(officerRepository.save(officer));
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body("The officer profile conflicts with an existing record.");
        }
    }

    @GetMapping("/list")
    public ResponseEntity<List<Officer>> getAllOfficers(
            HttpServletRequest request,
            @SessionAttribute(name = AuthController.STAFF_ROLE_SESSION_ATTRIBUTE, required = false) String role) {
        if (officeAccess.enabled() && !"SUPER_ADMIN".equals(role)) {
            var scope = officeAccess.requireScope(request);
            return ResponseEntity.ok(officerRepository.findById(scope.officerId()).stream().toList());
        }
        return ResponseEntity.ok(officerRepository.findAll());
    }

    @Transactional
    @PutMapping("/{id}")
    public ResponseEntity<?> updateOfficer(
            @PathVariable Long id,
            @RequestBody OfficerUpdate update,
            @SessionAttribute(name = AuthController.STAFF_ROLE_SESSION_ATTRIBUTE, required = false) String role) {
        if (!"ADMIN".equals(role) && !"SUPER_ADMIN".equals(role)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }

        Officer officer = officerRepository.findById(id).orElse(null);
        if (officer == null) {
            return ResponseEntity.notFound().build();
        }

        String name = clean(update.name());
        String mobile = clean(update.mobileNumber());
        String employeeId = clean(update.employeeId());
        String department = clean(update.department());
        String paName = update.hasPA() ? clean(update.paName()) : null;
        String paMobile = update.hasPA() ? clean(update.paMobileNumber()) : null;
        if (name == null || (!officeAccess.enabled() && (mobile == null || !mobile.matches("[+]91[0-9]{10}")))
                || (mobile != null && mobile.length() > 40)
                || name.length() > 255 || (employeeId != null && employeeId.length() > 255)
                || (department != null && department.length() > 255)
                || (update.hasPA() && (paName == null || paName.length() > 255
                        || paMobile == null || !paMobile.matches("[+]91[0-9]{10}")))) {
            return ResponseEntity.badRequest().body("Enter a name and valid WhatsApp phone numbers.");
        }

        String oldName = officer.getName();
        if (!officeAccess.enabled() && !oldName.equals(name) && officerRepository.existsByName(name)) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body("An officer with that name already exists.");
        }
        if (employeeId != null && officerRepository.existsByEmployeeIdAndIdNot(employeeId, id)) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body("That employee ID is already in use.");
        }

        officer.setName(name);
        officer.setEmployeeId(employeeId);
        officer.setDepartment(department);
        officer.setMobileNumber(mobile == null ? "" : mobile);
        officer.setHasPA(update.hasPA());
        officer.setPaName(paName);
        officer.setPaMobileNumber(paMobile);
        officerRepository.save(officer);

        if (!officeAccess.enabled() && !oldName.equals(name)) {
            visitorRepository.renameOfficerOnVisits(oldName, name);
        }
        return ResponseEntity.noContent().build();
    }

    private static String clean(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    public record OfficerUpdate(String name, String employeeId, String department, String mobileNumber,
                                boolean hasPA, String paName, String paMobileNumber) {}

    @PatchMapping("/{id}/pass-name")
    public ResponseEntity<Void> updatePassName(
            @PathVariable Long id,
            @RequestBody PassNameUpdate update,
            @SessionAttribute(name = AuthController.STAFF_ROLE_SESSION_ATTRIBUTE, required = false) String role) {
        if (!"ADMIN".equals(role) && !"SUPER_ADMIN".equals(role)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }

        String passName = update.passName() == null ? "" : update.passName().trim();
        if (passName.length() > 120) {
            return ResponseEntity.badRequest().build();
        }

        return officerRepository.findById(id)
                .map(officer -> {
                    officer.setPassName(passName.isEmpty() ? null : passName);
                    officerRepository.save(officer);
                    return ResponseEntity.noContent().<Void>build();
                })
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    public record PassNameUpdate(String passName) {}

    @DeleteMapping("/delete/{id}")
    public ResponseEntity<?> deleteOfficer(@PathVariable Long id) {
        return officerRepository.findById(id).<ResponseEntity<?>>map(officer -> {
            if (visitorRepository.existsByContactPersonIgnoreCase(officer.getName())) {
                return ResponseEntity.status(HttpStatus.CONFLICT)
                        .body(java.util.Map.of("error", "An officer linked to visitor records cannot be deleted."));
            }
            try {
                officerRepository.delete(officer);
                return ResponseEntity.ok().build();
            } catch (org.springframework.dao.DataIntegrityViolationException ex) {
                return ResponseEntity.status(HttpStatus.CONFLICT)
                        .body(java.util.Map.of("error", "An officer linked to an office or tenure cannot be deleted."));
            }
        }).orElseGet(() -> ResponseEntity.notFound().build());
    }
}
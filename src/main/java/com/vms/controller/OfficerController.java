package com.vms.controller;

import com.vms.entity.Officer;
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
@CrossOrigin("*")
public class OfficerController {

    @Autowired
    private OfficerRepository officerRepository;

    @Autowired
    private VisitorRepository visitorRepository;

    @PostMapping("/add")
    public ResponseEntity<?> addOfficer(@RequestBody Officer officer) {
        try {
            return ResponseEntity.ok(officerRepository.save(officer));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body("Error: " + e.getMessage());
        }
    }

    @GetMapping("/list")
    public ResponseEntity<List<Officer>> getAllOfficers() {
        return ResponseEntity.ok(officerRepository.findAll());
    }

    @Transactional
    @PutMapping("/{id}")
    public ResponseEntity<?> updateOfficer(
            @PathVariable Long id,
            @RequestBody OfficerUpdate update,
            @SessionAttribute(name = AuthController.STAFF_ROLE_SESSION_ATTRIBUTE, required = false) String role) {
        if (!"ADMIN".equals(role)) {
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
        if (name == null || mobile == null || !mobile.matches("[+]91[0-9]{10}")
                || name.length() > 255 || (employeeId != null && employeeId.length() > 255)
                || (department != null && department.length() > 255)
                || (update.hasPA() && (paName == null || paName.length() > 255
                        || paMobile == null || !paMobile.matches("[+]91[0-9]{10}")))) {
            return ResponseEntity.badRequest().body("Enter a name and valid WhatsApp phone numbers.");
        }

        String oldName = officer.getName();
        if (!oldName.equals(name) && officerRepository.existsByName(name)) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body("An officer with that name already exists.");
        }
        if (employeeId != null && officerRepository.existsByEmployeeIdAndIdNot(employeeId, id)) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body("That employee ID is already in use.");
        }

        officer.setName(name);
        officer.setEmployeeId(employeeId);
        officer.setDepartment(department);
        officer.setMobileNumber(mobile);
        officer.setHasPA(update.hasPA());
        officer.setPaName(paName);
        officer.setPaMobileNumber(paMobile);
        officerRepository.save(officer);

        if (!oldName.equals(name)) {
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
        if (!"ADMIN".equals(role)) {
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
        officerRepository.deleteById(id);
        return ResponseEntity.ok().build();
    }
}
package com.vms.controller;

import com.vms.entity.Officer;
import com.vms.repository.OfficerRepository;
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

    @DeleteMapping("/delete/{id}")
    public ResponseEntity<?> deleteOfficer(@PathVariable Long id) {
        officerRepository.deleteById(id);
        return ResponseEntity.ok().build();
    }
}
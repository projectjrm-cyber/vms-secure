package com.vms.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

@Component
public class PoliceDirectoryProvider {
    private final Directory directory;

    public PoliceDirectoryProvider(ObjectMapper mapper) throws IOException {
        try (var stream = new ClassPathResource("reference/bengaluru-police-directory.json").getInputStream()) {
            directory = mapper.readValue(stream, Directory.class);
        }
        Map<String, Unit> units = new HashMap<>();
        Map<String, Integer> contacts = new HashMap<>();
        for (Unit unit : directory.units()) {
            if (units.putIfAbsent(unit.referenceId(), unit) != null || !directory.designations().contains(unit.designation())) {
                throw new IllegalStateException("Invalid directory entry: " + unit.referenceId());
            }
            if (unit.officer() != null) {
                count(contacts, unit.officer().officePhone());
                count(contacts, unit.officer().mobile());
            }
        }
        for (Unit unit : directory.units()) {
            var visited = new HashSet<String>();
            for (Unit ancestor = unit; ancestor != null;) {
                if (!visited.add(ancestor.referenceId())) {
                    throw new IllegalStateException("Circular directory reporting relationship");
                }
                String parent = ancestor.parentReferenceId();
                ancestor = parent == null ? null : units.get(parent);
                if (parent != null && ancestor == null) {
                    throw new IllegalStateException("Unknown directory parent: " + parent);
                }
            }
            if (unit.officer() != null) {
                var officer = unit.officer();
                flag(unit, contacts, "Office phone", officer.officePhone(), "(?:080)?[0-9]{8}");
                flag(unit, contacts, "Published mobile", officer.mobile(), "(?:[+]91)?[6-9][0-9]{9}");
            }
        }
    }

    private void count(Map<String, Integer> counts, String value) {
        if (value != null) counts.merge(value, 1, Integer::sum);
    }

    private void flag(Unit unit, Map<String, Integer> counts, String label, String value, String pattern) {
        if (value == null) return;
        if (!value.matches(pattern)) unit.warnings().add(label + " has an unexpected format");
        if (counts.get(value) > 1) unit.warnings().add(label + " appears more than once");
    }

    public Directory snapshot() {
        return directory;
    }

    public record Directory(String source, String sourceUpdatedOn, String organization,
                            String verificationStatus, String commonOfficePhone,
                            List<String> designations, List<Unit> units) {}
    public record Unit(String referenceId, String officeName, String designation, String division,
                       String parentReferenceId, ReferenceOfficer officer, List<String> warnings) {
        public Unit {
            warnings = new java.util.ArrayList<>();
        }
    }
    public record ReferenceOfficer(String fullName, String service, String officePhone,
                                   String mobile, String photoPath) {}
}

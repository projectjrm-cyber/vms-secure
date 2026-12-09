package com.vms.controller;

import com.vms.service.PoliceDirectoryProvider;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class PoliceDirectoryController {
    private final PoliceDirectoryProvider directory;

    private final String referenceRoot;

    public PoliceDirectoryController(PoliceDirectoryProvider directory,
            @org.springframework.beans.factory.annotation.Value("${vms.release.reference-root:}") String referenceRoot) {
        this.directory = directory;
        this.referenceRoot = referenceRoot;
    }

    @GetMapping("/api/admin/officer-directory/scope")
    public java.util.Map<String, String> scope() {
        return java.util.Map.of("referenceRoot", referenceRoot);
    }

    @GetMapping("/api/admin/officer-directory")
    public PoliceDirectoryProvider.Directory directory() {
        var snapshot = directory.snapshot();
        if (referenceRoot.isBlank()) return snapshot;
        var entries = snapshot.units().stream().filter(unit -> referenceRoot.equals(unit.referenceId())
                || referenceRoot.equals(unit.parentReferenceId())).toList();
        return new PoliceDirectoryProvider.Directory(snapshot.source(), snapshot.sourceUpdatedOn(), snapshot.organization(),
                snapshot.verificationStatus(), snapshot.commonOfficePhone(),
                entries.stream().map(PoliceDirectoryProvider.Unit::designation).distinct().toList(), entries);
    }
}

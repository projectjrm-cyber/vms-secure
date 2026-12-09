package com.vms.controller;

import com.vms.config.SessionAccessInterceptor;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Set;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@Profile("!centralized")
@RequestMapping("/api/visitors")
public class LegacyVisitorDecisionController {
    private final JdbcClient jdbc;

    public LegacyVisitorDecisionController(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @PutMapping("/{id}/decision")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void decide(HttpServletRequest request, @PathVariable long id, @RequestBody Decision input) {
        var session = request.getSession(false);
        String role = (String) session.getAttribute(AuthController.STAFF_ROLE_SESSION_ATTRIBUTE);
        if (!Set.of("ADMIN", "SUPER_ADMIN").contains(role)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        if (!"APPROVED".equals(input.status()) && !"REJECTED".equals(input.status())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Select Approved or Rejected");
        }
        int updated = jdbc.sql("""
                UPDATE visitors SET status = :status, officer_decision = :status, handled_by = 'OFFICER'
                WHERE id = :id AND status = 'PENDING' AND check_out_time IS NULL
                """).param("id", id).param("status", input.status()).update();
        if (updated == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Pending visit not available for a decision");
        }
    }

    public record Decision(String status) {}
}

package com.vms.controller;

import com.vms.service.VisitHandoverService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("centralized")
@RequestMapping("/api/visitors")
public class VisitHandoverController {
    private final VisitHandoverService handovers;

    public VisitHandoverController(VisitHandoverService handovers) {
        this.handovers = handovers;
    }

    @GetMapping("/handovers")
    public VisitHandoverService.Queue list(HttpServletRequest request) {
        return handovers.queue(request);
    }

    @PutMapping("/{id}/decision")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void decide(HttpServletRequest request, @PathVariable Long id, @RequestBody Decision decision) {
        handovers.decide(request, id, decision.status());
    }

    @PutMapping("/handovers/{id}/checkout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void checkout(HttpServletRequest request, @PathVariable Long id) {
        handovers.checkout(request, id);
    }

    public record Decision(String status) {}
}

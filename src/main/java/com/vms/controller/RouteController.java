package com.vms.controller;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
public class RouteController {

    // 1. Root mapping for Login
    @GetMapping("/")
    public String login() {
        return "forward:/login.html";
    }

    // 2. Mapping for the Operational Dashboard (Visitors)
    @GetMapping({"/dashboard", "/centralized-visitor-history", "/audit-logs", "/office-activity"})
    public String showDashboard() {
        return "forward:/dashboard.html";
    }

    // 3. NEW: Mapping for the Officer Management Page (Admins)
    @GetMapping("/admin")
    public String showAdminPage() {
        return "forward:/admin.html";
    }
}
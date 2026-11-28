package com.vms.service;

import com.vms.dto.LoginRequest;
import com.vms.entity.LoginAudit;
import com.vms.entity.User;
import com.vms.repository.LoginAuditRepository;
import com.vms.repository.UserRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;

@Service
public class AuthService {

    @Autowired
    private UserRepository userRepo;

    @Autowired
    private LoginAuditRepository auditRepo;

    /**
     * Handles authentication and initiates the login audit record.
     */
    public String login(LoginRequest request) {
        // Find user by username
        User user = userRepo.findByUsername(request.getUsername())
                .orElse(null);

        if (user == null || !user.getPassword().equals(request.getPassword())) {
            return "Invalid Credentials";
        }

        // 1. Create and Save Login Audit record
        LoginAudit audit = new LoginAudit();
        audit.setUserId(user.getId());
        audit.setLoginTime(LocalDateTime.now());
        auditRepo.save(audit);

        // 2. Return role-based success message
        return "Login Successful : " + user.getRole();
    }

    /**
     * Finds the active session, sets logout time, and calculates duration.
     */
    public String logoutUser(Long userId) {
        // Find the most recent login record for this specific user
        LoginAudit audit = auditRepo.findTopByUserIdOrderByLoginTimeDesc(userId);

        if (audit == null || audit.getLogoutTime() != null) {
            return "No active session found for this user.";
        }

        LocalDateTime logoutTime = LocalDateTime.now();
        audit.setLogoutTime(logoutTime);

        // Calculate Duration between login and now
        Duration duration = Duration.between(audit.getLoginTime(), logoutTime);

        long hours = duration.toHours();
        int minutes = duration.toMinutesPart();
        int seconds = duration.toSecondsPart();

        // Format duration as HH:mm:ss for the loggedHours column
        String timeString = String.format("%02d:%02d:%02d", hours, minutes, seconds);
        audit.setLoggedHours(timeString);

        auditRepo.save(audit);

        return "Logout successful. Duration: " + timeString;
    }
}
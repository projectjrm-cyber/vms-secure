package com.vms.service;

import com.vms.dto.LoginRequest;
import com.vms.entity.LoginAudit;
import com.vms.entity.User;
import com.vms.repository.LoginAuditRepository;
import com.vms.repository.UserRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Optional;

import java.time.Duration;
import java.time.LocalDateTime;

@Service
public class AuthService {

    @Autowired
    private UserRepository userRepo;

    @Autowired
    private LoginAuditRepository auditRepo;

    private static final String PASSWORD_PREFIX = "{pbkdf2}";
    private final Pbkdf2PasswordEncoder passwords = Pbkdf2PasswordEncoder.defaultsForSpringSecurity_v5_8();

    public String encodePassword(String password) {
        return PASSWORD_PREFIX + passwords.encode(password);
    }

    @Transactional
    public Optional<User> login(LoginRequest request) {
        return userRepo.findByUsername(request.getUsername()).filter(user -> {
            String stored = user.getPassword();
            if (!Boolean.TRUE.equals(user.getActive()) || stored == null) {
                return false;
            }

            boolean encoded = stored.startsWith(PASSWORD_PREFIX);
            boolean matches = encoded
                    ? passwords.matches(request.getPassword(), stored.substring(PASSWORD_PREFIX.length()))
                    : MessageDigest.isEqual(stored.getBytes(StandardCharsets.UTF_8),
                            request.getPassword().getBytes(StandardCharsets.UTF_8));
            if (!matches) {
                return false;
            }

            if (!encoded) {
                user.setPassword(encodePassword(request.getPassword()));
            }
            LoginAudit audit = new LoginAudit();
            audit.setUserId(user.getId());
            audit.setLoginTime(LocalDateTime.now());
            auditRepo.save(audit);
            return true;
        });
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
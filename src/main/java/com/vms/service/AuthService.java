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

    @Autowired
    private org.springframework.jdbc.core.simple.JdbcClient jdbc;

    @org.springframework.beans.factory.annotation.Value("${vms.centralized.enabled:false}")
    private boolean centralized;

    private static final String PASSWORD_PREFIX = "{pbkdf2}";
    private final Pbkdf2PasswordEncoder passwords = Pbkdf2PasswordEncoder.defaultsForSpringSecurity_v5_8();

    public String encodePassword(String password) {
        return PASSWORD_PREFIX + passwords.encode(password);
    }

    @Transactional
    public Optional<AuthenticatedLogin> login(LoginRequest request) {
        return userRepo.findByUsername(request.getUsername()).filter(user -> {
            String stored = user.getPassword();
            if (!Boolean.TRUE.equals(user.getActive()) || stored == null) {
                return false;
            }

            boolean encoded = stored.startsWith(PASSWORD_PREFIX);
            if ("admin".equalsIgnoreCase(user.getUsername()) && retiredPassword(request.getPassword())) {
                return false;
            }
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
            return true;
        }).map(user -> {
            LoginAudit audit = new LoginAudit();
            audit.setUserId(user.getId());
            audit.setLoginTime(LocalDateTime.now());
            Long auditId = auditRepo.save(audit).getId();
            if (centralized) recordLoginOffice(user.getId(), auditId);
            return new AuthenticatedLogin(user, auditId);
        });
    }

    private boolean retiredPassword(String password) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(password.getBytes(StandardCharsets.UTF_8));
            byte[] retired = java.util.HexFormat.of().parseHex("4587bf9d583f91cdb727670f5d0ce011c2278df8e911c066a92cfa7e3eba40eb");
            return MessageDigest.isEqual(digest, retired);
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private void recordLoginOffice(Long userId, Long auditId) {
        jdbc.sql("""
                UPDATE login_audit SET office_id = (
                    SELECT min(o.id) FROM office_memberships m
                    JOIN offices o ON o.id = m.office_id AND o.active
                    LEFT JOIN organizational_units u ON u.id = o.unit_id
                    JOIN officer_tenures t ON t.office_id = o.id AND t.ends_on IS NULL
                    JOIN officers f ON f.id = t.officer_id AND f.active
                    WHERE m.user_id = :user AND (u.id IS NULL OR u.active)
                      AND m.starts_on <= CAST(now() AT TIME ZONE 'Asia/Kolkata' AS date)
                      AND (m.ends_on IS NULL OR m.ends_on > CAST(now() AT TIME ZONE 'Asia/Kolkata' AS date))
                      AND t.starts_on <= CAST(now() AT TIME ZONE 'Asia/Kolkata' AS date)
                      AND (m.officer_tenure_id IS NULL OR m.officer_tenure_id = t.id)
                    HAVING count(DISTINCT o.id) = 1
                ) WHERE id = :audit
                """).param("audit", auditId).param("user", userId).update();
    }

    public record AuthenticatedLogin(User user, Long auditId) {}

    @Transactional
    public void logoutSession(Long auditId) {
        if (auditId == null) return;
        LoginAudit audit = auditRepo.findForLogout(auditId).orElse(null);
        if (audit == null || audit.getLogoutTime() != null) return;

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

    }
}

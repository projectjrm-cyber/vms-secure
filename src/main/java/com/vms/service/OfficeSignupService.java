package com.vms.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class OfficeSignupService {
    private final JdbcClient jdbc;
    private final boolean enabled;
    private final String referenceRoot;
    private final org.springframework.security.crypto.password.Pbkdf2PasswordEncoder codes =
            org.springframework.security.crypto.password.Pbkdf2PasswordEncoder.defaultsForSpringSecurity_v5_8();

    public OfficeSignupService(JdbcClient jdbc, @Value("${vms.centralized.enabled:false}") boolean enabled,
                               @Value("${vms.release.reference-root:}") String referenceRoot) {
        this.jdbc = jdbc;
        this.enabled = enabled;
        this.referenceRoot = referenceRoot;
    }

    public boolean enabled() {
        return enabled;
    }

    public List<OfficeOption> options() {
        if (!enabled) return List.of();
        return jdbc.sql("""
                SELECT o.id, o.name FROM offices o
                JOIN organizational_units u ON u.id = o.unit_id AND u.active
                JOIN officer_tenures t ON t.office_id = o.id AND t.ends_on IS NULL
                    AND t.starts_on <= CAST(now() AT TIME ZONE 'Asia/Kolkata' AS date)
                JOIN officers f ON f.id = t.officer_id AND f.active
                WHERE o.active AND o.signup_code_hash IS NOT NULL AND (:root = '' OR o.unit_id IN (
                    SELECT subtree.unit_id FROM offices root
                    JOIN organizational_units division ON division.id = root.unit_id AND division.division_root
                    JOIN reporting_unit_tree(root.unit_id, false) subtree ON true
                    WHERE root.code = :root AND root.active))
                ORDER BY o.name, o.id
                """).param("root", referenceRoot).query(OfficeOption.class).list();
    }


    public boolean matchesCode(Long office, String code) {
        if (code == null || code.length() < 12 || code.length() > 128) return false;
        return jdbc.sql("SELECT signup_code_hash FROM offices WHERE id = :id AND active AND signup_code_hash IS NOT NULL FOR SHARE")
                .param("id", office).query(String.class).optional().filter(hash -> codes.matches(code, hash)).isPresent();
    }

    @org.springframework.transaction.annotation.Transactional
    public void setCode(Long office, String code) {
        if (code == null || code.isBlank() || code.length() < 12 || code.length() > 128) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST,
                    "Use an office signup code of 12–128 characters");
        }
        jdbc.sql("LOCK TABLE offices IN SHARE ROW EXCLUSIVE MODE").update();
        boolean used = jdbc.sql("SELECT signup_code_hash FROM offices WHERE id <> :id AND signup_code_hash IS NOT NULL")
                .param("id", office).query(String.class).list().stream().anyMatch(hash -> codes.matches(code, hash));
        if (used) throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,
                "This signup code is assigned to another office");
        int changed = jdbc.sql("UPDATE offices SET signup_code_hash = :hash WHERE id = :id")
                .param("hash", codes.encode(code)).param("id", office).update();
        if (changed != 1) throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND);
    }

    public void assign(Long user, Long office) {
        jdbc.sql("UPDATE users SET office_id = :office WHERE id = :user")
                .param("user", user).param("office", office).update();
        jdbc.sql("""
                INSERT INTO office_memberships(user_id, office_id, starts_on)
                VALUES (:user, :office, CAST(now() AT TIME ZONE 'Asia/Kolkata' AS date))
                """).param("user", user).param("office", office).update();
        jdbc.sql("""
                INSERT INTO audit_events(actor_user_id, actor_type, action, office_id, record_type, record_id)
                VALUES (:user, 'USER', 'OFFICE_SELF_REGISTRATION', :office, 'USER', :user)
                """).param("user", user).param("office", office).update();
    }

    public record OfficeOption(Long id, String name) {}
}

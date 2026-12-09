package com.vms.controller;

import com.vms.config.SessionAccessInterceptor;
import com.vms.service.AuthService;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.sql.Types;
import java.util.List;
import java.util.Locale;
import java.util.Set;

@RestController
@Profile("migration")
@RequestMapping("/api/admin")
public class OrganizationAdminController {
    private final JdbcClient jdbc;
    private final AuthService auth;


    public OrganizationAdminController(JdbcClient jdbc, AuthService auth) {
        this.jdbc = jdbc;
        this.auth = auth;
    }

    @GetMapping("/officer-profiles/{id}")
    public OfficerDetails officerDetails(@PathVariable Long id) {
        return jdbc.sql("""
                SELECT designation_id, service_category, division, office_phone
                FROM officers WHERE id = :id
                """).param("id", id).query(OfficerDetails.class).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @PutMapping("/officer-profiles/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void updateOfficerDetails(@PathVariable Long id, @RequestBody OfficerDetails details) {
        int count = jdbc.sql("""
                UPDATE officers SET designation_id = :designation, service_category = :category,
                    division = :division, office_phone = :phone WHERE id = :id
                """).param("id", id).param("designation", details.designationId(), Types.BIGINT)
                .param("category", optional(details.serviceCategory(), 60), Types.VARCHAR)
                .param("division", optional(details.division(), 150), Types.VARCHAR)
                .param("phone", optional(details.officePhone(), 40), Types.VARCHAR).update();
        if (count == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }

    public record OfficerDetails(Long designationId, String serviceCategory, String division, String officePhone) {}

    @GetMapping("/designations")
    public List<Designation> designations() {
        return jdbc.sql("SELECT id, code, name FROM officer_designations ORDER BY name").query(Designation.class).list();
    }

    @PostMapping("/designations")
    @ResponseStatus(HttpStatus.CREATED)
    public Designation createDesignation(@RequestBody Designation input) {
        String name = required(input.name(), 150);
        String code = input.code() == null || input.code().isBlank()
                ? "CUSTOM_" + java.util.UUID.randomUUID().toString().replace("-", "").toUpperCase(Locale.ROOT)
                : required(input.code(), 60).toUpperCase(Locale.ROOT);
        try {
            return jdbc.sql("""
                    INSERT INTO officer_designations(code, name) VALUES (:code, :name)
                    RETURNING id, code, name
                    """).param("code", code).param("name", name).query(Designation.class).single();
        } catch (DataIntegrityViolationException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Designation code is in use");
        }
    }

    @GetMapping("/units")
    public List<Unit> units() {
        return jdbc.sql("""
                SELECT id, name, parent_id, department, division, active, division_root
                FROM organizational_units ORDER BY name, id
                """).query(Unit.class).list();
    }

    @PostMapping("/units")
    @ResponseStatus(HttpStatus.CREATED)
    public Unit createUnit(@RequestBody Unit unit) {
        return saveUnit(null, unit);
    }

    @PutMapping("/units/{id}")
    public Unit updateUnit(@PathVariable Long id, @RequestBody Unit unit) {
        return saveUnit(id, unit);
    }

    private Unit saveUnit(Long id, Unit unit) {
        String sql = id == null ? """
                INSERT INTO organizational_units(name, parent_id, department, division, active, division_root)
                VALUES (:name, :parent, :department, :division, :active, coalesce(:divisionRoot, false))
                """ : """
                UPDATE organizational_units SET name = :name, parent_id = :parent,
                    department = :department, division = :division, active = :active, division_root = coalesce(:divisionRoot, division_root) WHERE id = :id
                """;
        try {
            var statement = jdbc.sql(sql + " RETURNING id, name, parent_id, department, division, active, division_root")
                    .param("name", required(unit.name(), 150))
                    .param("parent", unit.parentId(), Types.BIGINT)
                    .param("department", optional(unit.department(), 150), Types.VARCHAR)
                    .param("division", optional(unit.division(), 150), Types.VARCHAR)
                    .param("active", !Boolean.FALSE.equals(unit.active()))
                    .param("divisionRoot", unit.divisionRoot(), Types.BOOLEAN);
            if (id != null) statement.param("id", id);
            return statement.query(Unit.class).optional()
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        } catch (DataIntegrityViolationException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Invalid or circular reporting relationship");
        }
    }

    @GetMapping("/users")
    public List<Account> users() {
        return jdbc.sql("SELECT id, username, full_name, role, active FROM users ORDER BY username, id")
                .query(Account.class).list();
    }

    @PostMapping("/users")
    @Transactional
    @ResponseStatus(HttpStatus.CREATED)
    public Account createUser(@RequestBody AccountInput input) {
        lockAccounts();
        String username = required(input.username(), 120);
        if (jdbc.sql("SELECT EXISTS (SELECT 1 FROM users WHERE username = :username)")
                .param("username", username).query(Boolean.class).single()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Username is already in use");
        }
        return jdbc.sql("""
                INSERT INTO users(username, full_name, password, role, active)
                VALUES (:username, :name, :password, :role, :active)
                RETURNING id, username, full_name, role, active
                """).param("username", username).param("name", required(input.fullName(), 150))
                .param("password", password(input.password())).param("role", role(input.role()))
                .param("active", Boolean.TRUE.equals(input.active())).query(Account.class).single();
    }

    @PutMapping("/users/{id}")
    @Transactional
    public Account updateUser(@PathVariable Long id, @RequestBody AccountInput input,
                              @SessionAttribute(SessionAccessInterceptor.USER_ID) Long actor) {
        lockAccounts();
        String role = role(input.role());
        boolean active = Boolean.TRUE.equals(input.active());
        if (actor.equals(id) && (!active || !role.equals("SUPER_ADMIN"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "An administrator cannot revoke their own administration access");
        }
        return jdbc.sql("""
                UPDATE users SET full_name = :name, role = :role, active = :active,
                    password = coalesce(:password, password)
                WHERE id = :id RETURNING id, username, full_name, role, active
                """).param("id", id).param("name", required(input.fullName(), 150))
                .param("role", role).param("active", active)
                .param("password", input.password() == null || input.password().isBlank() ? null : password(input.password()), Types.VARCHAR)
                .query(Account.class).optional().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @GetMapping("/users/{id}/permissions")
    public List<Permission> permissions(@PathVariable Long id) {
        return jdbc.sql("""
                SELECT office_id, operation, include_descendants, required_role, required_designation_id FROM organizational_permissions
                WHERE user_id = :id ORDER BY office_id, operation
                """).param("id", id).query(Permission.class).list();
    }

    @PutMapping("/users/{id}/permissions")
    @Transactional
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void grant(@PathVariable Long id, @RequestBody Permission permission,
                      @SessionAttribute(SessionAccessInterceptor.USER_ID) Long actor) {
        changePermission(id, permission, actor, false);
    }

    @DeleteMapping("/users/{id}/permissions")
    @Transactional
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(@PathVariable Long id, @RequestBody Permission permission,
                       @SessionAttribute(SessionAccessInterceptor.USER_ID) Long actor) {
        changePermission(id, permission, actor, true);
    }

    private void changePermission(Long id, Permission permission, Long actor, boolean revoke) {
        if (permission.officeId() == null || permission.operation() == null
                || !Set.of("REPORT", "HISTORY", "EXPORT_HISTORY", "OFFICE_ACTIVITY").contains(permission.operation())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid office or operation");
        }
        String sql = revoke ? """
                DELETE FROM organizational_permissions WHERE user_id = :user AND office_id = :office AND operation = :operation
                """ : """
                INSERT INTO organizational_permissions(user_id, office_id, operation, include_descendants,
                    required_role, required_designation_id)
                VALUES (:user, :office, :operation, :descendants, :role, :designation)
                ON CONFLICT (user_id, office_id, operation)
                DO UPDATE SET include_descendants = EXCLUDED.include_descendants, required_role = EXCLUDED.required_role,
                    required_designation_id = EXCLUDED.required_designation_id
                """;
        var statement = jdbc.sql(sql).param("user", id).param("office", permission.officeId())
                .param("operation", permission.operation());
        if (!revoke) statement.param("descendants", permission.includeDescendants())
                .param("role", permission.requiredRole() == null ? null : role(permission.requiredRole()), Types.VARCHAR)
                .param("designation", permission.requiredDesignationId(), Types.BIGINT);
        statement.update();
        jdbc.sql("""
                INSERT INTO audit_events(actor_user_id, actor_type, action, office_id, record_type, record_id, scope_summary)
                VALUES (:actor, 'USER', :action, :office, 'USER', :user, :operation)
                """).param("actor", actor).param("office", permission.officeId()).param("user", id)
                .param("operation", permission.operation()).param("action", revoke ? "PERMISSION_REVOKED" : "PERMISSION_GRANTED").update();
    }

    private void lockAccounts() {
        jdbc.sql("LOCK TABLE users IN SHARE ROW EXCLUSIVE MODE").update();
    }

    private String password(String value) {
        if (value == null || value.length() < 12 || value.length() > 200) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a password with 12–200 characters");
        }
        return auth.encodePassword(value);
    }

    private static String role(String value) {
        if (value == null || !Set.of("RECEPTIONIST", "OFFICER", "ADMIN", "SUPER_ADMIN").contains(value)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Select a valid role");
        }
        return value;
    }

    private static String required(String value, int max) {
        String cleaned = optional(value, max);
        if (cleaned == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A required field is empty");
        return cleaned;
    }

    private static String optional(String value, int max) {
        if (value == null || value.isBlank()) return null;
        String cleaned = value.trim();
        if (cleaned.length() > max) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Field is too long");
        return cleaned;
    }

    public record Designation(Long id, String code, String name) {}
    public record Unit(Long id, String name, Long parentId, String department, String division, Boolean active, Boolean divisionRoot) {}
    public record Account(Long id, String username, String fullName, String role, Boolean active) {}
    public record AccountInput(String username, String fullName, String password, String role, Boolean active) {}
    public record Permission(Long officeId, String operation, boolean includeDescendants,
                             String requiredRole, Long requiredDesignationId) {}
}

package com.vms.controller;

import com.vms.dto.LoginRequest;
import com.vms.config.SessionAccessInterceptor;
import com.vms.entity.User;
import com.vms.repository.UserRepository;
import com.vms.service.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.Map;


@RestController
@RequestMapping("/auth")
public class AuthController {

    public static final String STAFF_ROLE_SESSION_ATTRIBUTE = "visitorRegistrationStaffRole";
    public static final String STAFF_NAME_SESSION_ATTRIBUTE = "visitorRegistrationStaffName";

    @Autowired
    private AuthService authService;

    @Autowired
    private UserRepository userRepo;

    @Autowired
    private com.vms.service.OfficeSignupService officeSignup;

    @Autowired
    private org.springframework.jdbc.core.simple.JdbcClient jdbc;

    @GetMapping("/registration-offices")
    public Map<String, Object> registrationOffices() {
        return Map.of("required", officeSignup.enabled(), "offices", officeSignup.options());
    }

    /**
     * Handles User Registration.
     * Self-registration creates a receptionist account.
     */
    @org.springframework.transaction.annotation.Transactional
    @PostMapping("/register")
    public ResponseEntity<?> register(@RequestBody RegistrationRequest request) {
        Map<String, String> errors = new java.util.LinkedHashMap<>();
        String username = request.username() == null ? "" : request.username().strip();
        String mobile = request.mobile() == null ? "" : request.mobile().strip().replaceAll("[ \\t-]", "");
        String fullName = request.fullName() == null ? "" : request.fullName().replaceAll("(?U)\\s+", " ").strip();
        String password = request.password();
        if (!username.matches("[A-Za-z0-9._-]{3,30}")) {
            errors.put("username", "Use 3–30 letters, numbers, periods, underscores, or hyphens.");
        }
        if (!mobile.matches("(?:[+]91)?[6-9][0-9]{9}")) {
            errors.put("mobile", "Enter a 10-digit Indian mobile number starting with 6, 7, 8, or 9.");
        }
        if (!fullName.isEmpty() && (fullName.length() > 100 || !fullName.matches("\\p{L}[\\p{L}\\p{M} .'’\\-]*"))) {
            errors.put("fullName", "Use up to 100 characters with letters, spaces, periods, apostrophes, or hyphens.");
        }
        if (password == null || password.isBlank() || password.length() < 12 || password.length() > 128) {
            errors.put("password", "Use a password with 12–128 characters.");
        }
        if (request.confirmPassword() == null || request.confirmPassword().isEmpty()
                || !request.confirmPassword().equals(password)) {
            errors.put("confirmPassword", "Re-enter the same password.");
        }
        if (officeSignup.enabled() && (request.officeId() == null
                || officeSignup.options().stream().noneMatch(office -> office.id().equals(request.officeId())))) {
            errors.put("officeId", "Select an available office.");
        }
        if (officeSignup.enabled() && !errors.containsKey("officeId")
                && !officeSignup.matchesCode(request.officeId(), request.officeCode())) {
            errors.put("officeCode", "Enter the registration code for this office.");
        }
        if (!errors.isEmpty()) return ResponseEntity.badRequest().body(Map.of("errors", errors));

        jdbc.sql("LOCK TABLE users IN SHARE ROW EXCLUSIVE MODE").update();
        if (userRepo.existsByUsernameIgnoreCase(username)) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("errors", Map.of("username", "This username is already in use.")));
        }

        User user = new User();
        user.setUsername(username);
        user.setMobile(mobile.startsWith("+91") ? mobile : "+91" + mobile);
        user.setFullName(fullName.isEmpty() ? username : fullName);
        user.setRole("RECEPTIONIST");
        user.setPassword(authService.encodePassword(password));
        user.setActive(true);

        userRepo.saveAndFlush(user);
        if (officeSignup.enabled()) officeSignup.assign(user.getId(), request.officeId());
        return ResponseEntity.ok(Map.of("status", "success", "message", "Account created. You can sign in now."));
    }

    /**
     * Handles Secure Login.
     * Returns structured JSON. HashMap is used to prevent NullPointerExceptions.
     */
    @PostMapping("/login")
    public ResponseEntity<?> login(@RequestBody LoginRequest request, HttpServletRequest servletRequest) {
        try {
            if (request.getUsername() == null || request.getUsername().isBlank() ||
                    request.getPassword() == null || request.getPassword().isBlank()) {
                return ResponseEntity.badRequest().body(Map.of("message", "Username and Password are required"));
            }

            var login = authService.login(request).orElse(null);
            if (login == null) {
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                        .body(Map.of("status", "error", "message", "Invalid credentials or inactive account"));
            }

            User user = login.user();
            String staffName = user.getFullName() == null || user.getFullName().isBlank()
                    ? user.getUsername() : user.getFullName();
            HttpSession session = servletRequest.getSession();
            authService.logoutSession((Long) session.getAttribute(SessionAccessInterceptor.LOGIN_AUDIT_ID));
            servletRequest.changeSessionId();
            session.setAttribute(SessionAccessInterceptor.LOGIN_AUDIT_ID, login.auditId());
            session.setAttribute(SessionAccessInterceptor.USER_ID, user.getId());
            session.setAttribute(SessionAccessInterceptor.CREDENTIAL_VERSION, SessionAccessInterceptor.credentialVersion(user));
            session.setAttribute(STAFF_NAME_SESSION_ATTRIBUTE, staffName);
            session.setAttribute(STAFF_ROLE_SESSION_ATTRIBUTE, user.getRole());

            Map<String, Object> responseData = new HashMap<>();
            responseData.put("status", "success");
            responseData.put("userId", user.getId());
            responseData.put("userName", staffName);
            responseData.put("role", user.getRole() != null ? user.getRole() : "USER");
            responseData.put("message", "Welcome, " + staffName);
            return ResponseEntity.ok(responseData);
        } catch (Exception e) {
            e.printStackTrace(); // Log trace for debugging
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of(
                    "status", "error",
                    "message", "Login Error: " + e.getMessage()
            ));
        }
    }

    /**
     * Handles Logout.
     */
    @PostMapping("/logout")
    public ResponseEntity<Void> logout(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session != null) {
            authService.logoutSession((Long) session.getAttribute(SessionAccessInterceptor.LOGIN_AUDIT_ID));
            session.invalidate();
        }
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/logout/{userId}")
    public ResponseEntity<Void> logoutLegacy(@PathVariable Long userId, HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session == null || !userId.equals(session.getAttribute(SessionAccessInterceptor.USER_ID))) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        return logout(request);
    }

    public record RegistrationRequest(String username, String password, String mobile, String fullName, Long officeId, String confirmPassword, String officeCode) {
    }
}

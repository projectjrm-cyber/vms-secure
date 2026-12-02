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

    /**
     * Handles User Registration.
     * Self-registration creates a receptionist account.
     */
    @PostMapping("/register")
    public ResponseEntity<?> register(@RequestBody RegistrationRequest request) {
        User user = new User();
        user.setUsername(request.username());
        user.setPassword(request.password());
        user.setMobile(request.mobile());
        user.setFullName(request.fullName());
        try {
            if (user.getUsername() == null || user.getUsername().isBlank() ||
                    user.getPassword() == null || user.getPassword().isBlank() ||
                    user.getMobile() == null || user.getMobile().isBlank()) {
                return ResponseEntity.badRequest().body(Map.of("message", "Username, Password, and Mobile Number are mandatory!"));
            }

            if (userRepo.findByUsername(user.getUsername()).isPresent()) {
                return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("message", "Username already exists!"));
            }

            user.setRole("RECEPTIONIST");
            user.setPassword(authService.encodePassword(user.getPassword()));
            if (user.getFullName() == null || user.getFullName().isBlank()) user.setFullName(user.getUsername());
            user.setActive(true);

            userRepo.save(user);
            return ResponseEntity.ok(Map.of("status", "success", "message", "Registration successful!"));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("message", "Registration failed"));
        }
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

            User user = authService.login(request).orElse(null);
            if (user == null) {
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                        .body(Map.of("status", "error", "message", "Invalid credentials or inactive account"));
            }

            String staffName = user.getFullName() == null || user.getFullName().isBlank()
                    ? user.getUsername() : user.getFullName();
            HttpSession session = servletRequest.getSession();
            servletRequest.changeSessionId();
            session.setAttribute(SessionAccessInterceptor.USER_ID, user.getId());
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
            Long userId = (Long) session.getAttribute(SessionAccessInterceptor.USER_ID);
            session.invalidate();
            if (userId != null) {
                authService.logoutUser(userId);
            }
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

    public record RegistrationRequest(String username, String password, String mobile, String fullName) {
    }
}

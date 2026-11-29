package com.vms.controller;

import com.vms.dto.LoginRequest;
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
import java.util.Optional;

@RestController
@RequestMapping("/auth")
@CrossOrigin(origins = "*")
public class AuthController {

    static final String STAFF_ROLE_SESSION_ATTRIBUTE = "visitorRegistrationStaffRole";
    static final String STAFF_NAME_SESSION_ATTRIBUTE = "visitorRegistrationStaffName";

    @Autowired
    private AuthService authService;

    @Autowired
    private UserRepository userRepo;

    /**
     * Handles User Registration.
     * Sets default role to RECEPTIONIST if not provided.
     */
    @PostMapping("/register")
    public ResponseEntity<?> register(@RequestBody User user) {
        try {
            if (user.getUsername() == null || user.getUsername().isBlank() ||
                    user.getPassword() == null || user.getPassword().isBlank() ||
                    user.getMobile() == null || user.getMobile().isBlank()) {
                return ResponseEntity.badRequest().body(Map.of("message", "Username, Password, and Mobile Number are mandatory!"));
            }

            if (userRepo.findByUsername(user.getUsername()).isPresent()) {
                return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("message", "Username already exists!"));
            }

            if (user.getRole() == null) user.setRole("RECEPTIONIST");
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

            // Triggers audit record through AuthService
            String result = authService.login(request);

            if (result != null && result.toLowerCase().contains("login successful")) {
                Optional<User> userOpt = userRepo.findByUsername(request.getUsername());
                if (userOpt.isPresent()) {
                    User user = userOpt.get();

                    if (!user.getActive()) {
                        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("message", "Account deactivated"));
                    }

                    // FIX: Using HashMap instead of Map.of to safely handle null database fields
                    Map<String, Object> responseData = new HashMap<>();
                    responseData.put("status", "success");
                    responseData.put("userId", user.getId());
                    String staffName = user.getFullName() == null || user.getFullName().isBlank()
                            ? user.getUsername() : user.getFullName();
                    HttpSession session = servletRequest.getSession();
                    servletRequest.changeSessionId();
                    session.setAttribute(STAFF_NAME_SESSION_ATTRIBUTE, staffName);
                    session.setAttribute(STAFF_ROLE_SESSION_ATTRIBUTE, user.getRole());
                    responseData.put("userName", staffName);
                    responseData.put("role", user.getRole() != null ? user.getRole() : "USER");
                    responseData.put("message", "Welcome, " + (user.getFullName() != null ? user.getFullName() : user.getUsername()));

                    return ResponseEntity.ok(responseData);
                }
            }

            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of(
                    "status", "error",
                    "message", result != null ? result : "Invalid Credentials"
            ));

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
            session.invalidate();
        }
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/logout/{userId}")
    public ResponseEntity<Map<String, String>> logout(@PathVariable Long userId, HttpServletRequest request) {
        logout(request);
        try {
            String status = authService.logoutUser(userId);
            return ResponseEntity.ok(Map.of("message", status));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("message", "Logout failed"));
        }
    }
}
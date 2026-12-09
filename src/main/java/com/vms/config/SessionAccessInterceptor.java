package com.vms.config;

import com.vms.controller.AuthController;
import com.vms.entity.User;
import com.vms.repository.UserRepository;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.HttpMethod;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

@Component
public class SessionAccessInterceptor implements HandlerInterceptor {

    public static final String LOGIN_AUDIT_ID = "vms.loginAuditId";
    public static final String USER_ID = "vms.authenticatedUserId";
    public static final String CREDENTIAL_VERSION = "vms.credentialVersion";

    public static String credentialVersion(User user) {
        String password = user.getPassword();
        if (password == null) return "";
        try {
            byte[] fingerprint = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(password.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(fingerprint);
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
    private final UserRepository users;
    private final boolean centralized;

    public SessionAccessInterceptor(UserRepository users, @Value("${vms.centralized.enabled:false}") boolean centralized) {
        this.users = users;
        this.centralized = centralized;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        HttpSession session = request.getSession(false);
        Long id = session == null ? null : (Long) session.getAttribute(USER_ID);
        User user = id == null ? null : users.findById(id).orElse(null);
        if (user == null || !Boolean.TRUE.equals(user.getActive())
                || (session.getAttribute(CREDENTIAL_VERSION) instanceof String version && !version.equals(credentialVersion(user)))) {
            if (session != null) {
                session.invalidate();
            }
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            return false;
        }

        response.setHeader("Cache-Control", "no-store");
        String role = user.getRole();
        String path = String.valueOf(request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE));
        boolean superAdmin = "SUPER_ADMIN".equalsIgnoreCase(role);
        boolean admin = superAdmin || !centralized && "ADMIN".equalsIgnoreCase(role);
        boolean restrictedAdmin = path.startsWith("/api/admin/");
        boolean adminAction = (path.startsWith("/api/officers/") && !HttpMethod.GET.matches(request.getMethod()))
                || path.startsWith("/api/visitors/action/");
        boolean mutation = adminAction || !HttpMethod.GET.matches(request.getMethod())
                && !HttpMethod.HEAD.matches(request.getMethod());
        if ((centralized && path.startsWith("/visitor-data/")) || (restrictedAdmin && !superAdmin) || (adminAction && !admin) || (mutation && "cross-site".equals(request.getHeader("Sec-Fetch-Site")))) {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            return false;
        }

        String name = user.getFullName() == null || user.getFullName().isBlank()
                ? user.getUsername() : user.getFullName();
        session.setAttribute(AuthController.STAFF_NAME_SESSION_ATTRIBUTE, name);
        session.setAttribute(AuthController.STAFF_ROLE_SESSION_ATTRIBUTE, role);
        return true;
    }
}

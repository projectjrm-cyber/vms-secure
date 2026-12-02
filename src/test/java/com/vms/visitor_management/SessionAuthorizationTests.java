package com.vms.visitor_management;

import com.vms.VisitorManagementApplication;
import com.vms.config.SessionAccessInterceptor;
import com.vms.entity.Officer;
import com.vms.entity.User;
import com.vms.entity.Visitor;
import com.vms.repository.OfficerRepository;
import com.vms.repository.UserRepository;
import com.vms.repository.VisitorRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = VisitorManagementApplication.class)
@AutoConfigureMockMvc
@Transactional
class SessionAuthorizationTests {

    @Autowired MockMvc mvc;
    @Autowired UserRepository users;
    @Autowired OfficerRepository officers;
    @Autowired VisitorRepository visitors;

    @Test
    void adminCannotDeleteAnOfficerWithRecordedVisits() throws Exception {
        User admin = new User();
        admin.setUsername("admin-test-" + UUID.randomUUID());
        admin.setRole("ADMIN");
        admin.setActive(true);
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(SessionAccessInterceptor.USER_ID, users.saveAndFlush(admin).getId());

        Officer officer = new Officer();
        officer.setName("Test officer " + UUID.randomUUID());
        officer.setMobileNumber("+910000000001");
        officer = officers.saveAndFlush(officer);
        Visitor visit = new Visitor();
        visit.setContactPerson(officer.getName());
        visitors.saveAndFlush(visit);

        mvc.perform(delete("/api/officers/delete/{id}", officer.getId()).session(session))
                .andExpect(status().isConflict());
        assertThat(officers.existsById(officer.getId())).isTrue();
    }

    @Test
    void privateDataRequiresAServerSessionAndRoleHeadersGrantNoAccess() throws Exception {
        mvc.perform(get("/api/visitors").header("X-User-Role", "ADMIN"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/visitors/photo/1")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/visitors/id-proof/1")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/officers/list")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/whatsapp/webhook")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).param("From", "whatsapp:+910000000000"))
                .andExpect(status().isForbidden());
    }

    @Test
    void publicRegistrationCannotSetRoleAndDeactivationRevokesExistingSession() throws Exception {
        String name = "test-" + UUID.randomUUID();
        String password = "test-" + UUID.randomUUID();
        mvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"%s","password":"%s","mobile":"9000000001","role":"SUPER_ADMIN"}
                                """.formatted(name, password)))
                .andExpect(status().isOk());

        var user = users.findByUsername(name).orElseThrow();
        assertThat(user.getRole()).isEqualTo("RECEPTIONIST");
        assertThat(user.getPassword()).startsWith("{pbkdf2}").isNotEqualTo(password);
        var result = mvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"username":"%s","password":"%s"}
                                """.formatted(name, password)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.role").value("RECEPTIONIST"))
                .andReturn();

        MockHttpSession session = (MockHttpSession) result.getRequest().getSession(false);
        assertThat(session.getAttribute(SessionAccessInterceptor.USER_ID)).isEqualTo(user.getId());
        mvc.perform(get("/api/visitors").session(session)).andExpect(status().isOk());
        mvc.perform(delete("/api/visitors/clear").session(session).header("X-User-Role", "ADMIN"))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/officers/delete/1").session(session).header("X-User-Role", "ADMIN"))
                .andExpect(status().isForbidden());

        user.setActive(false);
        users.saveAndFlush(user);
        mvc.perform(get("/api/visitors").session(session)).andExpect(status().isUnauthorized());
        assertThat(session.isInvalid()).isTrue();
    }
}

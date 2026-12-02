package com.vms.visitor_management;

import com.vms.VisitorManagementApplication;
import com.vms.config.SessionAccessInterceptor;
import com.vms.entity.User;
import com.vms.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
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
@EnabledIfEnvironmentVariable(named = "SPRING_PROFILES_ACTIVE", matches = ".*\\bmigration\\b.*")
class OfficeAdminTests {

    @Autowired MockMvc mvc;
    @Autowired UserRepository users;
    @Autowired JdbcClient jdbc;

    @Test
    void superAdminCanConfigureFiveOfficesAndOrdinaryAdminCannot() throws Exception {
        mvc.perform(get("/api/admin/offices").session(sessionFor("ADMIN")))
                .andExpect(status().isForbidden());

        MockHttpSession session = sessionFor("SUPER_ADMIN");
        create(session, "commissioner", "Commissioner Office", "COMMISSIONER");
        for (int i = 1; i <= 4; i++) {
            create(session, "dcp-" + i, "DCP Office " + i, "DCP");
        }
        mvc.perform(get("/api/admin/offices").session(session))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(5));

        long id = jdbc.sql("SELECT id FROM offices WHERE code = 'DCP-1'").query(Long.class).single();
        mvc.perform(put("/api/admin/offices/{id}", id).session(session).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"DCP South","active":false}
                                """))
                .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("DCP South"))
                .andExpect(jsonPath("$.active").value(false));

        Long actorId = (Long) session.getAttribute(SessionAccessInterceptor.USER_ID);
        long count = jdbc.sql("SELECT count(*) FROM audit_events WHERE actor_user_id = :actor")
                .param("actor", actorId).query(Long.class).single();
        assertThat(count).isEqualTo(6);
    }

    private MockHttpSession sessionFor(String role) {
        User user = new User();
        user.setUsername("office-test-" + UUID.randomUUID());
        user.setRole(role);
        user.setActive(true);
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(SessionAccessInterceptor.USER_ID, users.saveAndFlush(user).getId());
        return session;
    }

    private void create(MockHttpSession session, String code, String name, String type) throws Exception {
        mvc.perform(post("/api/admin/offices").session(session).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"code":"%s","name":"%s","officeType":"%s"}
                                """.formatted(code, name, type)))
                .andExpect(status().isCreated());
    }
}

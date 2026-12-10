package com.vms.visitor_management;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vms.VisitorManagementApplication;
import com.vms.config.SessionAccessInterceptor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = VisitorManagementApplication.class, properties = {
        "vms.messaging.auth-token=fixture-auth-token", "vms.links.public-base-url=http://localhost:8080",
        "vms.messaging.account-sid=", "vms.messaging.whatsapp-number=", "vms.release.reference-root=",
        "vms.messaging.mock=true", "vms.messaging.worker-enabled=false",
        "VMS_META_APP_SECRET=fixture-meta-secret", "VMS_META_PHONE_ID=123456", "VMS_META_ACCESS_TOKEN=fixture-token",
        "VMS_META_BUSINESS_ID=654321", "VMS_META_GRAPH_VERSION=v23.0",
        "VMS_META_TEMPLATE=visitor_notification", "VMS_META_VERIFY_TOKEN=fixture-verify"
})
@AutoConfigureMockMvc
@Transactional
@EnabledIfEnvironmentVariable(named = "SPRING_PROFILES_ACTIVE", matches = ".*\\bcentralized\\b.*")
class CentralizedOfficeTests {
    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired ObjectMapper json;
    @Autowired com.vms.repository.VisitorRepository repository;
    @Autowired jakarta.persistence.EntityManager entityManager;

    @Test
    void globallyEnabledNotificationsUseVerifiedMappingsForEachOffice() throws Exception {
        MockHttpSession admin = session("notification-route-admin", "SUPER_ADMIN");
        Office first = createOffice(admin, 1);
        Office second = createOffice(admin, 2);
        for (Office office : new Office[]{first, second}) {
            String recipient = office == first ? "+919999999991" : "+919999999992";
            mvc.perform(put("/api/admin/offices/{id}/notification", office.id()).session(admin)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"recipient\":\"" + recipient + "\",\"verified\":true}"))
                    .andExpect(status().isNoContent());
        }
        mvc.perform(put("/api/admin/settings/whatsapp").session(admin).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"provider\":\"META\"}"))
                .andExpect(status().isOk());

        long firstVisit = register(first, "First Visitor", "9000000001", "3456");
        long secondVisit = register(second, "Second Visitor", "9000000002", "3456");
        assertThat(jdbc.sql("""
                SELECT recipient FROM whatsapp_outbox WHERE visit_id IN (:first, :second) ORDER BY recipient
                """).param("first", firstVisit).param("second", secondVisit).query(String.class).list())
                .containsExactly("+919999999991", "+919999999992");
        mvc.perform(get("/api/visitors/{id}", firstVisit).session(second.session()))
                .andExpect(status().isNotFound());
    }

    @Test
    void registersSeparateVisitsWithSharedIdentityAndKeepsOfficeRecordsPrivate() throws Exception {
        MockHttpSession admin = session("super-test", "SUPER_ADMIN");
        Office first = createOffice(admin, 1);
        Office second = createOffice(admin, 2);
        mvc.perform(get("/api/offices/current").session(first.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scope.officerName").value(first.officer()))
                .andExpect(jsonPath("$.scope.designation").value("Deputy Commissioner of Police"))
                .andExpect(jsonPath("$.stations[0].name").value(first.station()));

        var portrait = new MockMultipartFile("photo", "portrait.jpg", "image/jpeg",
                new byte[] {(byte) 0xff, (byte) 0xd8, (byte) 0xff, (byte) 0xd9});
        mvc.perform(multipart(org.springframework.http.HttpMethod.PUT, "/api/admin/offices/{id}/incumbent/portrait", first.id())
                        .file(portrait).session(admin)).andExpect(status().isNoContent());
        mvc.perform(get("/api/offices/current/portrait").session(first.session()))
                .andExpect(status().isOk()).andExpect(content().contentType(MediaType.IMAGE_JPEG))
                .andExpect(content().bytes(portrait.getBytes()));
        mvc.perform(get("/api/offices/current/portrait").session(second.session())).andExpect(status().isNotFound());

        long firstVisit = register(first, "Demo One", "9000000001", "3456");
        long secondVisit = register(second, "Demo One", "+91 9000000001", "3456");
        assertThat(profile(firstVisit)).isEqualTo(profile(secondVisit));

        mvc.perform(get("/api/visitors").session(first.session()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
        mvc.perform(get("/api/visitors/history").param("mobileNumber", "9000000001").session(second.session()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.previousVisitCount").value(1))
                .andExpect(jsonPath("$.visits[0].id").value(secondVisit));
        for (String path : new String[] {"/api/visitors/{id}", "/api/visitors/photo/{id}", "/api/visitors/id-proof/{id}"}) {
            mvc.perform(get(path, firstVisit).session(second.session())).andExpect(status().isNotFound());
        }
        mvc.perform(put("/api/visitors/checkout/{id}", firstVisit).session(second.session()))
                .andExpect(status().isNotFound());
        mvc.perform(put("/api/visitors/checkout/{id}", firstVisit).session(first.session()))
                .andExpect(status().isOk());

        long anotherPerson = register(first, "Demo Two", "9000000001", "1234");
        assertThat(profile(anotherPerson)).isNotEqualTo(profile(firstVisit));
        mvc.perform(get("/api/visitors/history").param("mobileNumber", "9000000001").session(first.session()))
                .andExpect(status().isConflict());
        mvc.perform(multipart("/api/visitors/entry").file(photo()).session(first.session())
                        .param("fullName", "Demo Three").param("mobileNumber", "9000000002")
                        .param("policeStation", second.station()).param("contactPerson", first.officer())
                        .param("purpose","Enquiry").param("idType","Aadhaar").param("idProofLast4","1234"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void transferKeepsHistoryAndHandsOverOnlyUnresolvedVisits() throws Exception {
        MockHttpSession admin = session("transfer-admin", "SUPER_ADMIN");
        Office office = createOffice(admin, 3);
        Office other = createOffice(admin, 4);
        long outgoing = officerId(office.officer());
        long oldTenure = currentTenure(office.id());
        MockHttpSession oldOfficer = session("outgoing-officer", "OFFICER");
        assign(admin, office.id(), oldOfficer, outgoing);
        long pending = register(office, "Unresolved Demo", "9000000011", "3456");
        long closed = register(office, "Closed Demo", "9000000012", "1234");
        setNotificationSid(pending, "SM-outgoing-fixture");
        mvc.perform(put("/api/visitors/checkout/{id}", closed).session(office.session()))
                .andExpect(status().isOk());

        long incoming = jdbc.sql("""
                INSERT INTO officers(name, mobile_number, has_pa)
                VALUES ('Replacement Demo', '+910000000000', false) RETURNING id
                """).query(Long.class).single();
        mvc.perform(post("/api/admin/offices/{id}/transfer", office.id()).session(office.session())
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
        String payload = """
                {"expectedTenureId":%d,"incomingOfficerId":%d}
                """.formatted(oldTenure, incoming);
        mvc.perform(post("/api/admin/offices/{id}/transfer", office.id()).session(admin)
                        .contentType(MediaType.APPLICATION_JSON).content(payload))
                .andExpect(status().isOk()).andExpect(jsonPath("$.handedOverVisits").value(1))
                .andExpect(jsonPath("$.revokedAccounts").value(1));
        mvc.perform(post("/api/admin/offices/{id}/transfer", office.id()).session(admin)
                        .contentType(MediaType.APPLICATION_JSON).content(payload))
                .andExpect(status().isConflict());
        long newTenure = currentTenure(office.id());
        assertThat(newTenure).isNotEqualTo(oldTenure);
        assertThat(jdbc.sql("SELECT officer_tenure_id FROM visitors WHERE id = :id").param("id", pending)
                .query(Long.class).single()).isEqualTo(oldTenure);
        assertThat(jdbc.sql("SELECT officer_name_snapshot FROM visitors WHERE id = :id").param("id", pending)
                .query(String.class).single()).isEqualTo(office.officer());

        mvc.perform(get("/api/offices/current").session(oldOfficer)).andExpect(status().isForbidden());
        replyToNotification("SM-outgoing-fixture");
        assertThat(visitStatus(pending)).isEqualTo("PENDING");
        mvc.perform(get("/api/visitors").session(office.session()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/visitors/{id}", closed).session(office.session())).andExpect(status().isNotFound());
        mvc.perform(get("/api/visitors/handovers").session(other.session()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.entries.length()").value(0));
        mvc.perform(get("/api/visitors/handovers").session(office.session()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.entries[0].id").value(pending))
                .andExpect(jsonPath("$.mayDecide").value(false));

        MockHttpSession replacement = session("replacement-officer", "OFFICER");
        assign(admin, office.id(), replacement, incoming);
        mvc.perform(get("/api/offices/current").session(replacement)).andExpect(status().isOk())
                .andExpect(jsonPath("$.scope.officerName").value("Replacement Demo"));
        Office replacementOffice = new Office(office.id(), office.session(), "Replacement Demo", office.station());
        long newVisit = register(replacementOffice, "New Tenure Demo", "9000000013", "5678");
        jdbc.sql("""
                INSERT INTO office_notifications(office_id, officer_tenure_id, recipient, template_sid, verified, enabled)
                VALUES (:office, :tenure, '+910000000000', 'fixture-template', true, true)
                """).param("office", office.id()).param("tenure", currentTenure(office.id())).update();
        setNotificationSid(newVisit, "SM-incoming-fixture");
        replyToNotification("SM-incoming-fixture");
        assertThat(visitStatus(newVisit)).isEqualTo("APPROVED");
        var approve = """
                {"status":"APPROVED"}
                """;
        mvc.perform(put("/api/visitors/{id}/decision", pending).session(office.session())
                        .contentType(MediaType.APPLICATION_JSON).content(approve))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/visitors/{id}/decision", pending).session(replacement)
                        .contentType(MediaType.APPLICATION_JSON).content(approve))
                .andExpect(status().isNoContent());
        mvc.perform(put("/api/visitors/{id}/decision", pending).session(replacement)
                        .contentType(MediaType.APPLICATION_JSON).content(approve))
                .andExpect(status().isNotFound());
        mvc.perform(put("/api/visitors/handovers/{id}/checkout", pending).session(office.session()))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/visitors/handovers").session(replacement))
                .andExpect(status().isOk()).andExpect(jsonPath("$.entries.length()").value(0));
        assertThat(jdbc.sql("SELECT count(*) FROM audit_events WHERE record_id = :id AND record_type = 'VISIT'")
                .param("id", pending).query(Long.class).single()).isEqualTo(3L);
        mvc.perform(put("/api/admin/offices/officers/{id}/status", incoming).session(admin)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"active\":false}"))
                .andExpect(status().isConflict());
        mvc.perform(put("/api/admin/offices/officers/{id}/status", outgoing).session(admin)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"active\":false}"))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/admin/offices/{id}/tenures", office.id()).session(admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[1].officerActive").value(false));
    }

    private void setNotificationSid(long visit, String sid) {
        jdbc.sql("UPDATE visitors SET whatsapp_message_sid = :sid, notification_recipient = '+910000000000' WHERE id = :visit")
                .param("sid", sid).param("visit", visit).update();
    }

    private String visitStatus(long visit) {
        entityManager.flush();
        return jdbc.sql("SELECT status FROM visitors WHERE id = :visit").param("visit", visit).query(String.class).single();
    }

    private void replyToNotification(String sid) throws Exception {
        String sender = "whatsapp:+910000000000";
        String signed = "http://localhost:8080/api/whatsapp/webhookBodyAcceptFrom" + sender + "OriginalRepliedMessageSid" + sid;
        Mac mac = Mac.getInstance("HmacSHA1");
        mac.init(new SecretKeySpec("fixture-auth-token".getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
        String signature = Base64.getEncoder().encodeToString(mac.doFinal(signed.getBytes(StandardCharsets.UTF_8)));
        mvc.perform(post("/api/whatsapp/webhook").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .header("X-Twilio-Signature", signature).param("Body", "Accept")
                        .param("From", sender).param("OriginalRepliedMessageSid", sid))
                .andExpect(status().isOk());
    }

    private Long officerId(String name) {
        return jdbc.sql("SELECT id FROM officers WHERE name = :name").param("name", name).query(Long.class).single();
    }

    private Long currentTenure(long officeId) {
        return jdbc.sql("SELECT id FROM officer_tenures WHERE office_id = :id AND ends_on IS NULL")
                .param("id", officeId).query(Long.class).single();
    }

    private void assign(MockHttpSession admin, long office, MockHttpSession staff, Long officer) throws Exception {
        mvc.perform(put("/api/admin/offices/{id}/users/{userId}", office,
                        staff.getAttribute(SessionAccessInterceptor.USER_ID)).session(admin)
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"officerId":%d}
                                """.formatted(officer)))
                .andExpect(status().isNoContent());
    }

    @Test
    void dashboardAndHistoricalReportsEnforceOfficeAndExplicitGrants() throws Exception {
        MockHttpSession admin = session("report-admin", "SUPER_ADMIN");
        Office dcp = createOffice(admin, 6);
        Office commissioner = createOffice(admin, 7, "COMMISSIONER");
        long first = register(dcp, "Report Demo", "9000000071", "1234");
        long second = register(commissioner, "Report Demo", "9000000071", "1234");
        assertThat(profile(first)).isEqualTo(profile(second));

        mvc.perform(get("/api/reporting/dashboard").session(admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totals.visits").value(2))
                .andExpect(jsonPath("$.recent[0].fullName").isNotEmpty());
        mvc.perform(get("/api/reporting/dashboard").param("officeType", "DCP").session(admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totals.visits").value(1))
                .andExpect(jsonPath("$.purposes[0].total").value(1));
        mvc.perform(get("/api/reporting/dashboard").param("officeType", "COMMISSIONER").session(admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totals.visits").value(1));
        mvc.perform(get("/api/reporting/dashboard").param("officeId", String.valueOf(dcp.id()))
                        .param("from", "2020-01-01").param("to", "2020-01-02").param("tenure", "CURRENT").session(admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totals.visits").value(0));
        mvc.perform(get("/api/reporting/dashboard").param("officeId", String.valueOf(commissioner.id())).session(dcp.session()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totals.visits").value(1))
                .andExpect(jsonPath("$.recent[0].id").value(first));

        mvc.perform(get("/api/reporting/history").session(admin)).andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2));
        mvc.perform(get("/api/reporting/history/{id}", first).session(dcp.session())).andExpect(status().isForbidden());
        mvc.perform(get("/api/reporting/history").session(commissioner.session())).andExpect(status().isForbidden());
        long commissionerGrant = grant(admin, commissioner.session(), dcp.id(), "CURRENT_HISTORY");
        grant(admin, admin, dcp.id(), "CURRENT_HISTORY");

        mvc.perform(get("/api/reporting/history").param("mobile", "9000000071").param("size", "1")
                        .param("profileId", profile(first).toString()).session(commissioner.session()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.entries[0].id").value(first))
                .andExpect(jsonPath("$.profile.dcpVisits").value(1))
                .andExpect(jsonPath("$.profile.commissionerVisits").value(0));
        mvc.perform(get("/api/reporting/history/{id}", second).session(commissioner.session()))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/reporting/history/export").session(commissioner.session()))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/reporting/history/export").session(admin)).andExpect(status().isOk());
        grant(admin, admin, dcp.id(), "EXPORT_HISTORY");
        mvc.perform(get("/api/reporting/history/export").session(admin)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Scope Office 6")));
        mvc.perform(get("/api/reporting/report.csv").param("officeType", "DCP").session(admin))
                .andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.containsString("Total visits")));
        mvc.perform(get("/api/admin/history-grants/eligible-users").session(admin)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("scope-test-7")))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("scope-test-6"))));
        long incoming = jdbc.sql("""
                INSERT INTO officers(name, mobile_number, has_pa)
                VALUES ('Reporting Replacement', '+910000000000', false) RETURNING id
                """).query(Long.class).single();
        mvc.perform(post("/api/admin/offices/{id}/transfer", dcp.id()).session(admin)
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"expectedTenureId":%d,"incomingOfficerId":%d}
                                """.formatted(currentTenure(dcp.id()), incoming)))
                .andExpect(status().isOk());
        mvc.perform(get("/api/reporting/dashboard").param("tenure","PREVIOUS").session(admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totals.visits").value(1));
        mvc.perform(get("/api/reporting/history/{id}", first).session(commissioner.session()))
                .andExpect(status().isNotFound());
        long previousGrant = grant(admin, commissioner.session(), dcp.id(), "PREVIOUS_HISTORY");
        mvc.perform(get("/api/reporting/history").param("mobile","9000000071").param("tenure","PREVIOUS")
                        .session(commissioner.session()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.entries[0].incumbent").value("PREVIOUS"));
        mvc.perform(get("/api/reporting/history").session(commissioner.session()))
                .andExpect(status().isBadRequest());
        mvc.perform(delete("/api/admin/history-grants/{id}", previousGrant).session(admin))
                .andExpect(status().isNoContent());
        mvc.perform(delete("/api/admin/history-grants/{id}", commissionerGrant).session(admin))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/reporting/history").session(commissioner.session())).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/audit").session(admin)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("VISITOR_HISTORY_EXPORTED")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("HISTORICAL_VISIT_READ")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("VISITOR_REPORT_EXPORTED")));
    }

    @Test
    void directoryAndOperationalHierarchySupportIndependentAssignmentsAndRecursiveReports() throws Exception {
        MockHttpSession admin = session("hierarchy-admin-fixture", "SUPER_ADMIN");
        mvc.perform(get("/api/admin/officer-directory").session(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sourceUpdatedOn").value("2026-12-04"))
                .andExpect(jsonPath("$.units[?(@.officeName == 'DCP Electronic City')].officer.fullName",
                        org.hamcrest.Matchers.contains("Narayana M")));

        Office chief = createOffice(admin, 201, "COMMISSIONER");
        Office south = createOffice(admin, 202, "COMMISSIONER");
        Office north = createOffice(admin, 203, "COMMISSIONER");
        Office electronicCity = createOffice(admin, 204);
        setParent(admin, south, chief);
        setParent(admin, north, chief);
        setParent(admin, electronicCity, south);
        for (Office division : List.of(south, north)) {
            mvc.perform(put("/api/admin/units/{id}", unit(division)).session(admin)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(java.util.Map.of("name", division == south ? "South Division" : "North Division",
                                "parentId", unit(chief), "divisionRoot", true, "active", true))))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.divisionRoot").value(true));
        }


        long visit = register(electronicCity, "Synthetic South Visitor", "9000000204", "1234");
        register(north, "Synthetic North Visitor", "9000000203", "4567");
        grantReport(admin, south);
        mvc.perform(get("/api/reporting/options").session(south.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$.units[?(@.divisionRoot == true)].id",
                        org.hamcrest.Matchers.contains(unit(south).intValue())));
        mvc.perform(get("/api/reporting/dashboard").session(south.session())
                        .param("divisionId", unit(north).toString())).andExpect(status().isForbidden());
        mvc.perform(get("/api/reporting/dashboard").session(admin)
                        .param("divisionId", unit(south).toString()).param("unitId", unit(south).toString())
                        .param("descendantsOnly", "true")).andExpect(status().isOk())
                .andExpect(jsonPath("$.totals.visits").value(1));
        mvc.perform(get("/api/reporting/dashboard").session(admin)
                        .param("divisionId", unit(south).toString()).param("officeId", String.valueOf(south.id())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totals.visits").value(0));
        mvc.perform(get("/api/reporting/history").session(admin)
                        .param("divisionId", unit(south).toString())).andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1));
        grantReport(admin, chief);
        mvc.perform(get("/api/reporting/dashboard").session(south.session()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totals.visits").value(1));
        mvc.perform(get("/api/reporting/dashboard").session(chief.session()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totals.visits").value(2));
        mvc.perform(get("/api/reporting/dashboard").session(south.session()).param("officeId", String.valueOf(north.id())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totals.visits").value(0));
        mvc.perform(get("/api/visitors/photo/{id}", visit).session(south.session()))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/offices/current").session(south.session())
                        .param("operatingOffice", String.valueOf(electronicCity.id())))
                .andExpect(status().isForbidden());

        var designation = json.readTree(mvc.perform(post("/api/admin/designations").session(admin)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Synthetic Custom Designation\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
        var added = json.readTree(mvc.perform(post("/api/officers/add").session(admin)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Synthetic Manual Officer\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        long officer = added.get("id").asLong();
        for (int n : List.of(205, 206)) {
            var newOffice = json.readTree(mvc.perform(post("/api/admin/offices").session(admin)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(java.util.Map.of("name", "Additional office " + n, "code", "EXTRA-" + n))))
                    .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
            long id = newOffice.get("id").asLong();
            mvc.perform(post("/api/admin/offices/{id}/incumbent", id).session(admin)
                            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(java.util.Map.of(
                                "officerId", officer, "designationCode", designation.get("code").asText(),
                                "startsOn", "2024-01-01", "assignmentType", n == 205 ? "PRIMARY" : "ADDITIONAL_CHARGE"))))
                    .andExpect(status().isCreated());
            assign(admin, id, south.session(), officer);
        }
        mvc.perform(get("/api/offices/operational").session(south.session()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(3));
        var newUnit = json.readTree(mvc.perform(post("/api/admin/units").session(admin)
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(java.util.Map.of(
                                "name", "Electronic City ACP", "parentId", unit(electronicCity), "active", true))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
        mvc.perform(post("/api/admin/offices").session(admin).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(java.util.Map.of("name", "Electronic City ACP",
                                "code", "NEW-ECITY-ACP", "unitId", newUnit.get("id").asLong()))))
                .andExpect(status().isCreated());
        mvc.perform(get("/api/reporting/options").session(south.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$.offices[?(@.name == 'Electronic City ACP')].name",
                        org.hamcrest.Matchers.contains("Electronic City ACP")));
        mvc.perform(get("/api/reporting/options").session(north.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$.offices[?(@.name == 'Electronic City ACP')]").isEmpty());
        assertThat(jdbc.sql("SELECT registered_by_user_id FROM visitors WHERE id = :id")
                .param("id", visit).query(Long.class).single())
                .isEqualTo(electronicCity.session().getAttribute(SessionAccessInterceptor.USER_ID));
        mvc.perform(put("/api/admin/units/{id}", unit(chief)).session(admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(java.util.Map.of("name", "Cycle", "parentId", unit(electronicCity)))))
                .andExpect(status().isConflict());
    }

    private Long unit(Office office) {
        return jdbc.sql("SELECT unit_id FROM offices WHERE id = :id").param("id", office.id()).query(Long.class).single();
    }

    private void setParent(MockHttpSession admin, Office child, Office parent) throws Exception {
        mvc.perform(put("/api/admin/units/{id}", unit(child)).session(admin)
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(java.util.Map.of(
                                "name", "Fixture unit " + child.id(), "parentId", unit(parent)))))
                .andExpect(status().isOk());
    }

    private void grantReport(MockHttpSession admin, Office office) throws Exception {
        mvc.perform(put("/api/admin/users/{id}/permissions",
                        office.session().getAttribute(SessionAccessInterceptor.USER_ID)).session(admin)
                        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(java.util.Map.of(
                                "officeId", office.id(), "operation", "REPORT", "includeDescendants", true))))
                .andExpect(status().isNoContent());
    }

    @Test
    void auditLinksVisitorsAndLogoutToTheExactLoginSession() throws Exception {
        MockHttpSession admin = session("session-audit-admin", "SUPER_ADMIN");
        Office office = createOffice(admin, 208);
        mvc.perform(put("/api/admin/offices/{id}/signup-code", office.id()).session(admin)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"test-ecity-office-code\"}"))
                .andExpect(status().isNoContent());
        String credentials = """
                {"username":"audit-session-staff","password":"audit-test-password"}
                """;
        var registration = json.createObjectNode().put("username", "audit-session-staff")
                .put("password", "audit-test-password").put("confirmPassword", "audit-test-password").put("mobile", "9000000208")
                .put("officeId", office.id()).put("role", "SUPER_ADMIN");
        mvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(registration.deepCopy().put("officeId", Long.MAX_VALUE).toString()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.officeId").isNotEmpty());
        mvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(registration.deepCopy().put("officeCode", "incorrect-office-code").toString()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.officeCode").isNotEmpty());
        mvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(registration.put("officeCode", "test-ecity-office-code").toString()))
                .andExpect(status().isOk());
        MockHttpSession first = (MockHttpSession) mvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(credentials)).andExpect(status().isOk()).andExpect(jsonPath("$.role").value("RECEPTIONIST"))
                .andReturn().getRequest().getSession(false);
        mvc.perform(get("/api/offices/current").session(first)).andExpect(status().isOk())
                .andExpect(jsonPath("$.scope.officeId").value(office.id()));
        MockHttpSession second = (MockHttpSession) mvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(credentials)).andExpect(status().isOk()).andReturn().getRequest().getSession(false);
        register(new Office(office.id(), first, office.officer(), office.station()), "First Session Visitor", "9000000208", "1234");
        register(new Office(office.id(), second, office.officer(), office.station()), "Second Session Visitor", "9000000209", "5678");
        mvc.perform(post("/auth/logout").session(first)).andExpect(status().isNoContent());
        entityManager.flush();
        mvc.perform(get("/api/admin/audit/sessions").session(second)).andExpect(status().isForbidden());
        var activity = json.readTree(mvc.perform(get("/api/admin/audit/sessions").session(admin))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(activity.get(0).get("visitorEntries").asText()).contains("Second Session Visitor");
        assertThat(activity.get(0).get("logoutTime").isNull()).isTrue();
        assertThat(activity.get(1).get("visitorEntries").asText()).contains("First Session Visitor");
        assertThat(activity.get(1).get("logoutTime").isNull()).isFalse();
        assertThat(activity.get(1).get("duration").asText()).matches("\\d{2}:\\d{2}:\\d{2}");
        assertThat(activity.get(1).get("officerNames").asText()).isEqualTo(office.officer());
        assertThat(activity.get(1).get("officeNames").asText()).isEqualTo("Scope Office 208");
    }

    @Test
    void officeActivityHidesSiblingVisitsUntilScopedPermissionIsGranted() throws Exception {
        MockHttpSession admin = session("office-activity-admin", "SUPER_ADMIN");
        Office own = createOffice(admin, 209);
        Office child = createOffice(admin, 210);
        Office sibling = createOffice(admin, 211);
        setParent(admin, child, own);
        MockHttpSession officer = session("office-activity-officer", "OFFICER");
        assign(admin, own.id(), officer, officerId(own.officer()));
        register(own, "Activity Own Visitor", "9000000210", "1234");
        register(child, "Activity Child Visitor", "9000000211", "1234");
        register(sibling, "Activity Sibling Visitor", "9000000212", "1234");
        mvc.perform(get("/api/offices/activity").session(own.session())).andExpect(status().isForbidden());
        mvc.perform(get("/api/offices/activity").session(officer)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Activity Own Visitor")))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("Activity Child Visitor"))))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("Activity Sibling Visitor"))));
        mvc.perform(put("/api/admin/users/{id}/permissions", officer.getAttribute(SessionAccessInterceptor.USER_ID))
                        .session(admin).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(java.util.Map.of(
                                "officeId", own.id(), "operation", "OFFICE_ACTIVITY", "includeDescendants", true))))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/offices/activity").session(officer)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Activity Own Visitor")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Activity Child Visitor")))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("Activity Sibling Visitor"))));
    }

    @Test
    void replacementFormCreatesIncomingOfficerAndPreservesVisitAttribution() throws Exception {
        MockHttpSession admin = session("manual-transfer-admin", "SUPER_ADMIN");
        Office office = createOffice(admin, 207);
        long visit = register(office, "Manual Transfer Visitor", "9000000207", "1234");
        long outgoing = currentTenure(office.id());
        var details = new MockMultipartFile("officer", "officer.json", "application/json",
                json.writeValueAsBytes(java.util.Map.of("name", "New Incoming Officer", "expectedTenureId", outgoing,
                        "mobile", "9000000234", "serviceCategory", "IPS")));
        mvc.perform(multipart("/api/admin/offices/{id}/transfer/new-officer", office.id()).file(details).session(admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.handedOverVisits").value(1));
        assertThat(jdbc.sql("SELECT officer_name_snapshot FROM visitors WHERE id = :id")
                .param("id", visit).query(String.class).single()).isEqualTo(office.officer());
        assertThat(jdbc.sql("""
                SELECT o.name FROM officer_tenures t JOIN officers o ON o.id = t.officer_id
                WHERE t.office_id = :id AND t.ends_on IS NULL
                """).param("id", office.id()).query(String.class).single()).isEqualTo("New Incoming Officer");
    }

    @Test
    void centralizedScheduledCheckoutLeavesUnassignedLegacyVisitsUntouched() {
        long legacy = jdbc.sql("""
                INSERT INTO visitors(full_name, status, check_in_time)
                VALUES ('Unassigned legacy fixture', 'PENDING', TIMESTAMP '2024-02-10 08:00:00')
                RETURNING id
                """).query(Long.class).single();
        assertThat(repository.closeCentralizedOpenVisitsThrough(java.time.LocalDateTime.of(2024, 2, 10, 18, 0)))
                .isZero();
        assertThat(visitStatus(legacy)).isEqualTo("PENDING");
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void fiveOfficesCanRegisterAtOnceWithoutDuplicatingTheProfile() throws Exception {
        List<Office> offices = new ArrayList<>();
        MockHttpSession admin = session("concurrent-office-admin", "SUPER_ADMIN");
        var executor = Executors.newFixedThreadPool(5);
        List<Long> fixtureProfiles = new ArrayList<>();
        try {
            for (int i = 101; i <= 105; i++) {
                offices.add(createOffice(admin, i, i == 101 ? "COMMISSIONER" : "DCP"));
            }
            var barrier = new CyclicBarrier(5);
            List<Future<Long>> workers = new ArrayList<>();
            for (Office office : offices) {
                workers.add(executor.submit(() -> {
                    barrier.await(20, TimeUnit.SECONDS);
                    return register(office, "Concurrent Fixture", "9000000101", "9876");
                }));
            }
            List<Long> visitIds = new ArrayList<>();
            for (var task : workers) visitIds.add(task.get(30, TimeUnit.SECONDS));
            assertThat(visitIds).doesNotHaveDuplicates();
            fixtureProfiles.addAll(visitIds.stream().map(this::profile).distinct().toList());
            assertThat(fixtureProfiles).hasSize(1);
            for (int i = 0; i < offices.size(); i++) {
                mvc.perform(get("/api/visitors").session(offices.get(i).session()))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                        .andExpect(jsonPath("$[0].id").value(visitIds.get(i)))
                        .andExpect(jsonPath("$[0].currentVisitNumber").value(1));
                mvc.perform(get("/api/visitors/{id}", visitIds.get((i + 1) % 5)).session(offices.get(i).session()))
                        .andExpect(status().isNotFound());
            }
        } finally {
            executor.shutdownNow();
            executor.awaitTermination(30, TimeUnit.SECONDS);
            for (Office office : offices) {
                jdbc.sql("DELETE FROM visitors WHERE office_id = :office").param("office", office.id()).update();
                jdbc.sql("DELETE FROM audit_events WHERE office_id = :office").param("office", office.id()).update();
                jdbc.sql("DELETE FROM users WHERE id = :id").param("id",
                        office.session().getAttribute(SessionAccessInterceptor.USER_ID)).update();
                jdbc.sql("DELETE FROM office_police_stations WHERE office_id = :office").param("office", office.id()).update();
                jdbc.sql("DELETE FROM officer_tenures WHERE office_id = :office").param("office", office.id()).update();
                jdbc.sql("DELETE FROM offices WHERE id = :office").param("office", office.id()).update();
                jdbc.sql("DELETE FROM officers WHERE name = :name").param("name", office.officer()).update();
                jdbc.sql("DELETE FROM police_stations WHERE name = :name").param("name", office.station()).update();
            }
            for (Long profileId : fixtureProfiles) {
                jdbc.sql("DELETE FROM visitor_profiles WHERE id = :id").param("id", profileId).update();
            }
            jdbc.sql("DELETE FROM users WHERE id = :id").param("id",
                    admin.getAttribute(SessionAccessInterceptor.USER_ID)).update();
        }
    }

    private long grant(MockHttpSession admin, MockHttpSession recipient, long office, String permission) throws Exception {
        return Long.parseLong(mvc.perform(post("/api/admin/history-grants").session(admin)
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"userId":%d,"officeId":%d,"permission":"%s","authorizationReference":"TEST-APPROVAL"}
                        """.formatted(recipient.getAttribute(SessionAccessInterceptor.USER_ID), office, permission)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
    }

    private Office createOffice(MockHttpSession admin, int number) throws Exception {
        return createOffice(admin, number, "DCP");
    }

    private Office createOffice(MockHttpSession admin, int number, String officeType) throws Exception {
        String officer = "Scope Officer " + number;
        String station = "Scope Station " + number;
        long officeId = json.readTree(mvc.perform(post("/api/admin/offices").session(admin)
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"code":"SCOPE-%d","name":"Scope Office %d","officeType":"%s"}
                        """.formatted(number, number, officeType))).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString()).get("id").asLong();
        long officerId = jdbc.sql("""
                INSERT INTO officers (name, mobile_number, has_pa) VALUES (:name, '+910000000000', false) RETURNING id
                """).param("name", officer).query(Long.class).single();
        mvc.perform(post("/api/admin/offices/{id}/incumbent", officeId).session(admin)
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"officerId":%d,"designationCode":"%s","startsOn":"2024-01-01","serviceCategory":"IPS"}
                        """.formatted(officerId, officeType))).andExpect(status().isCreated());
        mvc.perform(post("/api/admin/offices/{id}/stations", officeId).session(admin)
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"code":"SCOPE-ST-%d","name":"%s"}
                        """.formatted(number, station))).andExpect(status().isCreated());
        MockHttpSession staff = session("scope-test-" + number, "RECEPTIONIST");
        mvc.perform(put("/api/admin/offices/{id}/users/{userId}", officeId,
                        staff.getAttribute(SessionAccessInterceptor.USER_ID)).session(admin)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isNoContent());
        return new Office(officeId, staff, officer, station);
    }

    private MockHttpSession session(String username, String role) {
        Long userId = jdbc.sql("INSERT INTO users (username, role, active) VALUES (:username, :role, true) RETURNING id")
                .param("username", username).param("role", role).query(Long.class).single();
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(SessionAccessInterceptor.USER_ID, userId);
        return session;
    }

    private long register(Office office, String name, String mobile, String last4) throws Exception {
        return json.readTree(mvc.perform(multipart("/api/visitors/entry").file(photo()).session(office.session())
                        .param("fullName", name).param("mobileNumber", mobile).param("policeStation", office.station())
                        .param("contactPerson", office.officer()).param("purpose", "Enquiry")
                        .param("idType", "Aadhaar").param("idProofLast4", last4))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("id").asLong();
    }

    private MockMultipartFile photo() {
        return PhotoFixture.upload();
    }

    private Long profile(long visit) {
        return jdbc.sql("SELECT visitor_profile_id FROM visitors WHERE id = :id")
                .param("id", visit).query(Long.class).single();
    }

    private record Office(long id, MockHttpSession session, String officer, String station) {}
}

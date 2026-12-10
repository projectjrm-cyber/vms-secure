package com.vms.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vms.config.SessionAccessInterceptor;
import com.vms.entity.Officer;
import com.vms.entity.User;
import com.vms.repository.OfficerRepository;
import com.vms.repository.UserRepository;
import com.vms.repository.VisitorRepository;
import java.net.http.HttpTimeoutException;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpSession;
import com.vms.visitor_management.PhotoFixture;
import com.vms.storage.LocalFileStorage;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "vms.messaging.worker-enabled=false",
        "vms.messaging.mock=false",
        "vms.daily-checkout.enabled=false",
        "vms.messaging.auth-token=fixture-token",
        "vms.messaging.account-sid=AC00000000000000000000000000000000",
        "vms.messaging.whatsapp-number=+919000000071",
        "vms.messaging.template-sid=HX00000000000000000000000000000000",
        "VMS_META_APP_SECRET=fixture-meta-secret",
        "VMS_META_PHONE_ID=123456", "VMS_META_ACCESS_TOKEN=fixture-token",
        "VMS_META_BUSINESS_ID=654321", "VMS_META_GRAPH_VERSION=v23.0",
        "VMS_META_TEMPLATE=visitor_notification", "VMS_META_VERIFY_TOKEN=fixture-verify"
})
@AutoConfigureMockMvc
@DisabledIfEnvironmentVariable(named = "SPRING_PROFILES_ACTIVE", matches = ".*centralized.*")
class WhatsAppRegistrationTests {
    private static final String SETTINGS = "/api/admin/settings/whatsapp";
    private static final String RECIPIENT = "+919999999991";
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired UserRepository users;
    @Autowired OfficerRepository officers;
    @Autowired VisitorRepository visits;
    @Autowired JdbcClient jdbc;
    @Autowired WhatsAppOutbox outbox;
    @Autowired HikariDataSource dataSource;
    @MockitoSpyBean LocalFileStorage storage;
    @MockitoSpyBean TwilioWhatsAppProvider twilio;
    @MockitoSpyBean MetaWhatsAppProvider meta;
    private MockHttpSession staff;
    private MockHttpSession admin;
    private long staffId;
    private long adminId;
    private Officer officer;

    @BeforeEach
    void prepare() throws Exception {
        doNothing().when(twilio).validate();
        doNothing().when(meta).validate();
        doNothing().when(twilio).reply(anyString(), anyString());
        doReturn(true).when(twilio).configured();
        doReturn(true).when(meta).configured();
        doReturn("SM-" + UUID.randomUUID()).when(twilio).send(anyString(), isNull(), anyList(), anyLong());
        doReturn("wamid-" + UUID.randomUUID()).when(meta).send(anyString(), isNull(), anyList(), anyLong());
        adminId = account("SUPER_ADMIN");
        staffId = account("RECEPTIONIST");
        admin = session(adminId);
        staff = session(staffId);
        officer = new Officer();
        officer.setName("Test officer " + UUID.randomUUID());
        officer.setMobileNumber(RECIPIENT);
        officer = officers.saveAndFlush(officer);
        settings(false, "TWILIO");
    }

    @AfterEach
    void cleanup() throws Exception {
        settings(false, "TWILIO");
        var attachmentKeys = jdbc.sql("SELECT photo_key FROM visitors WHERE contact_person = :officer AND photo_key IS NOT NULL")
                .param("officer", officer.getName()).query(String.class).list();
        jdbc.sql("DELETE FROM visitors WHERE contact_person = :officer")
                .param("officer", officer.getName()).update();
        for (String key : attachmentKeys) storage.delete(key);
        jdbc.sql("DELETE FROM whatsapp_settings_audit WHERE changed_by = :actor").param("actor", adminId).update();
        jdbc.sql("DELETE FROM login_audit WHERE user_id = :id").param("id", staffId).update();
        officers.deleteById(officer.getId());
        users.deleteAllById(java.util.List.of(staffId, adminId));
    }

    @Test
    void settingsAreSuperAdminOnlyAndProviderValidationPrecedesActivation() throws Exception {
        mvc.perform(get(SETTINGS)).andExpect(status().isUnauthorized());
        mvc.perform(get(SETTINGS).session(staff)).andExpect(status().isForbidden());
        mvc.perform(put(SETTINGS).session(staff).contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":true,\"provider\":\"META\"}")).andExpect(status().isForbidden());
        doReturn(false).when(meta).configured();
        mvc.perform(put(SETTINGS).session(admin).contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":true,\"provider\":\"META\"}")).andExpect(status().isBadRequest());
        doReturn(true).when(meta).configured();
        doThrow(new WhatsAppProvider.Rejected(401)).when(meta).validate();
        mvc.perform(put(SETTINGS).session(admin).contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":true,\"provider\":\"META\"}")).andExpect(status().isBadRequest());
        mvc.perform(get(SETTINGS).session(admin)).andExpect(jsonPath("$.enabled").value(false));
        settings(true, "TWILIO");
        assertThat(jdbc.sql("""
                SELECT count(*) FROM whatsapp_settings_audit WHERE changed_by = :actor
                  AND NOT old_enabled AND new_enabled AND new_provider = 'TWILIO'
                """).param("actor", adminId).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void disabledRegistrationIsIdempotentAndSupportsPassAndManualDecision() throws Exception {
        UUID key = UUID.randomUUID();
        long visit = register(key, staff, "SKIPPED_DISABLED");
        assertThat(register(key, staff, "SKIPPED_DISABLED")).isEqualTo(visit);
        mvc.perform(get("/api/visitors/entry/receipt/" + key).session(staff))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(visit));
        mvc.perform(get("/api/visitors/entry/receipt/" + key).session(admin))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/visitors/" + visit).session(staff)).andExpect(status().isOk());
        mvc.perform(get("/api/visitors/photo/" + visit).session(staff)).andExpect(status().isOk());
        mvc.perform(put("/api/visitors/" + visit + "/decision").session(staff)
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"APPROVED\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/visitors/" + visit + "/decision").session(admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"APPROVED\"}"))
                .andExpect(status().isNoContent());
        mvc.perform(put("/api/visitors/checkout/" + visit).session(staff)).andExpect(status().isOk());
        assertThat(visits.findById(visit).orElseThrow().getCheckOutTime()).isNotNull();
        settings(true, "TWILIO");
        outbox.process();
        verify(twilio, never()).send(anyString(), nullable(String.class), anyList(), anyLong());
    }

    @Test
    void concurrentClicksCreateOneVisitAndLogoutDoesNotCancelNotification() throws Exception {
        settings(true, "TWILIO");
        UUID key = UUID.randomUUID();
        var pool = Executors.newFixedThreadPool(6);
        try {
            var requests = new java.util.ArrayList<java.util.concurrent.Future<Long>>();
            for (int i = 0; i < 6; i++) {
                requests.add(pool.submit(() -> register(key, session(staffId), "QUEUED")));
            }
            long visit = requests.get(0).get(10, TimeUnit.SECONDS);
            for (var request : requests) assertThat(request.get(10, TimeUnit.SECONDS)).isEqualTo(visit);
            assertThat(jdbc.sql("SELECT count(*) FROM whatsapp_outbox WHERE visit_id = :id")
                    .param("id", visit).query(Long.class).single()).isEqualTo(1);
            mvc.perform(post("/auth/logout").session(staff)).andExpect(status().isNoContent());
            assertThat(visits.findById(visit).orElseThrow().getCheckOutTime()).isNull();
            outbox.process();
            verify(twilio).send(eq(RECIPIENT), isNull(), anyList(), anyLong());
            assertThat(outbox.status(visit)).isEqualTo("SUBMITTED");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void inFlightSendRetainsProviderAndSignedCallbacksAfterSwitch() throws Exception {
        settings(true, "TWILIO");
        String sid = "SM-" + UUID.randomUUID();
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(invocation -> {
            started.countDown();
            if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Dispatch was never released");
            return sid;
        }).when(twilio).send(anyString(), isNull(), anyList(), anyLong());
        long visit = register(UUID.randomUUID(), staff, "QUEUED");
        var pool = Executors.newSingleThreadExecutor();
        try {
            var processing = pool.submit(outbox::process);
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            settings(true, "META");
            long next = register(UUID.randomUUID(), staff, "QUEUED");
            mvc.perform(get("/api/visitors/" + next).session(staff)).andExpect(status().isOk());
            long job = jdbc.sql("SELECT id FROM whatsapp_outbox WHERE visit_id = :visit")
                    .param("visit", visit).query(Long.class).single();
            String statusUrl = "/api/whatsapp/status?job=" + job;
            String statusSignature = twilioSignature("http://localhost:8080" + statusUrl
                    + "MessageSid" + sid + "MessageStatusdelivered");
            mvc.perform(post(statusUrl).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                            .header("X-Twilio-Signature", statusSignature)
                            .param("MessageSid", sid).param("MessageStatus", "delivered"))
                    .andExpect(status().isOk());
            release.countDown();
            processing.get(10, TimeUnit.SECONDS);
            outbox.process();
            verify(meta).send(eq(RECIPIENT), isNull(), anyList(), anyLong());
            assertThat(outbox.status(visit)).isEqualTo("DELIVERED");
            assertThat(outbox.callbackVisit(WhatsAppProvider.Name.TWILIO, sid, RECIPIENT)).contains(visit);
            String sender = "whatsapp:" + RECIPIENT;
            String callback = "http://localhost:8080/api/whatsapp/webhook";
            String signature = twilioSignature(callback + "BodyApproveFrom" + sender + "OriginalRepliedMessageSid" + sid);
            mvc.perform(post("/api/whatsapp/webhook").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                            .header("X-Twilio-Signature", signature).param("From", sender).param("Body", "Approve")
                            .param("OriginalRepliedMessageSid", sid)).andExpect(status().isOk());
            assertThat(visits.findById(visit).orElseThrow().getOfficerDecision()).isEqualTo("APPROVED");
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void signedMetaDeliveryAndReplyStillWorkAfterSwitchingBackToTwilio() throws Exception {
        settings(true, "META");
        doReturn("wamid.fixture").when(meta).send(anyString(), isNull(), anyList(), anyLong());
        long visit = register(UUID.randomUUID(), staff, "QUEUED");
        outbox.process();
        settings(true, "TWILIO");
        String body = """
                {"entry":[{"changes":[{"field":"messages","value":{
                  "metadata":{"phone_number_id":"123456"},
                  "statuses":[{"id":"wamid.fixture","status":"delivered"}],
                  "messages":[{"from":"919999999991","context":{"id":"wamid.fixture"},
                               "button":{"payload":"REJECT_%d"}}]
                }}]}]}
                """.formatted(visit);
        mvc.perform(post("/api/whatsapp/meta/webhook").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());
        var mac = javax.crypto.Mac.getInstance("HmacSHA256");
        var utf8 = java.nio.charset.StandardCharsets.UTF_8;
        mac.init(new javax.crypto.spec.SecretKeySpec("fixture-meta-secret".getBytes(utf8), "HmacSHA256"));
        String signature = "sha256=" + java.util.HexFormat.of().formatHex(mac.doFinal(body.getBytes(utf8)));
        mvc.perform(post("/api/whatsapp/meta/webhook").contentType(MediaType.APPLICATION_JSON).content(body)
                        .header("X-Hub-Signature-256", signature)).andExpect(status().isOk());
        assertThat(outbox.status(visit)).isEqualTo("DELIVERED");
        assertThat(visits.findById(visit).orElseThrow().getOfficerDecision()).isEqualTo("REJECTED");
    }

    @Test
    void throttlingRetriesButAmbiguousTimeoutDoesNotAndDisablingSkipsPending() throws Exception {
        settings(true, "TWILIO");
        doThrow(new WhatsAppProvider.Rejected(429)).doThrow(new HttpTimeoutException("fixture timeout"))
                .when(twilio).send(anyString(), isNull(), anyList(), anyLong());
        long visit = register(UUID.randomUUID(), staff, "QUEUED");
        outbox.process();
        assertThat(outbox.status(visit)).isEqualTo("QUEUED");
        jdbc.sql("UPDATE whatsapp_outbox SET available_at = now() WHERE visit_id = :id").param("id", visit).update();
        outbox.process();
        assertThat(outbox.status(visit)).isEqualTo("UNKNOWN");
        long skipped = register(UUID.randomUUID(), staff, "QUEUED");
        settings(false, "TWILIO");
        settings(true, "TWILIO");
        outbox.process();
        assertThat(outbox.status(skipped)).isEqualTo("SKIPPED_DISABLED");
        verify(twilio, times(2)).send(anyString(), isNull(), anyList(), anyLong());
    }

    @Test
    void peakBatchPreservesDistinctVisitKeysWithoutSendingWhileDisabled() throws Exception {
        var pool = Executors.newFixedThreadPool(8);
        try {
            var requests = new java.util.ArrayList<java.util.concurrent.Future<Long>>();
            for (int i = 0; i < 50; i++) {
                long actor = i % 2 == 0 ? staffId : adminId;
                requests.add(pool.submit(() -> register(UUID.randomUUID(), session(actor), "SKIPPED_DISABLED")));
            }
            var ids = new java.util.HashSet<Long>();
            for (var request : requests) ids.add(request.get(20, TimeUnit.SECONDS));
            assertThat(ids).hasSize(50);
            verify(twilio, never()).send(anyString(), nullable(String.class), anyList(), anyLong());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void expiredCredentialAndAbandonedClaimNeverRetryAutomatically() throws Exception {
        settings(true, "TWILIO");
        doThrow(new WhatsAppProvider.Rejected(401)).when(twilio).send(anyString(), isNull(), anyList(), anyLong());
        long expired = register(UUID.randomUUID(), staff, "QUEUED");
        outbox.process();
        assertThat(outbox.status(expired)).isEqualTo("FAILED");

        long abandoned = register(UUID.randomUUID(), staff, "QUEUED");
        jdbc.sql("""
                UPDATE whatsapp_outbox SET status = 'DISPATCHING', provider = 'TWILIO',
                    claimed_at = now() - interval '3 minutes', attempts = 1
                WHERE visit_id = :id
                """).param("id", abandoned).update();
        outbox.process();
        assertThat(outbox.status(abandoned)).isEqualTo("UNKNOWN");
        verify(twilio).send(anyString(), isNull(), anyList(), anyLong());
    }

    @Test
    void databaseWriteFailureDoesNotReturnARegistrationReceipt() throws Exception {
        UUID key = UUID.randomUUID();
        mvc.perform(multipart("/api/visitors/entry")
                        .file(PhotoFixture.upload())
                        .param("registrationKey", key.toString()).param("fullName", "x".repeat(1000))
                        .param("mobileNumber", "9000000010").param("policeStation", "Test station")
                        .param("contactPerson", officer.getName()).param("purpose", "Test visit")
                        .param("idType", "Other").param("idProofLast4", "1234").session(staff))
                .andExpect(status().isInternalServerError()).andExpect(header().doesNotExist("X-VMS-Notification-Status"));
        mvc.perform(get("/api/visitors/entry/receipt/" + key).session(staff)).andExpect(status().isNotFound());
        var storedKey = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(storage).put(storedKey.capture(), any(byte[].class), eq("image/jpeg"));
        assertThat(storage.get(storedKey.getValue())).isEmpty();
    }

    @Test
    void storageFailureRollsBackAndRetrySavesOnePhoto() throws Exception {
        var key = UUID.randomUUID();
        doThrow(new java.io.IOException("simulated write failure")).doCallRealMethod()
                .when(storage).put(anyString(), any(byte[].class), eq("image/jpeg"));
        mvc.perform(registration(key, staff)).andExpect(status().isServiceUnavailable());
        mvc.perform(get("/api/visitors/entry/receipt/" + key).session(staff)).andExpect(status().isNotFound());
        long visit = register(key, staff, "SKIPPED_DISABLED");
        assertThat(register(key, staff, "SKIPPED_DISABLED")).isEqualTo(visit);
        var saved = visits.findById(visit).orElseThrow();
        assertThat(saved.getPhotoData()).isNull();
        assertThat(storage.get(saved.getPhotoKey())).isPresent();
        mvc.perform(get("/api/visitors/photo/" + visit).session(staff))
                .andExpect(status().isOk()).andExpect(content().contentType("image/jpeg"));
        mvc.perform(get("/api/visitors/photo/" + visit)).andExpect(status().isUnauthorized());
        verify(storage, times(2)).put(anyString(), any(byte[].class), eq("image/jpeg"));
    }

    @Test
    void concurrentManualApprovalAndRejectionResolveTheVisitOnce() throws Exception {
        long visit = register(UUID.randomUUID(), staff, "SKIPPED_DISABLED");
        var pool = Executors.newFixedThreadPool(2);
        try {
            var decisions = new java.util.ArrayList<java.util.concurrent.Future<Integer>>();
            for (String status : java.util.List.of("APPROVED", "REJECTED")) {
                decisions.add(pool.submit(() -> mvc.perform(put("/api/visitors/" + visit + "/decision")
                        .session(session(adminId)).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("status", status))))
                        .andReturn().getResponse().getStatus()));
            }
            assertThat(java.util.List.of(decisions.get(0).get(10, TimeUnit.SECONDS),
                    decisions.get(1).get(10, TimeUnit.SECONDS))).containsExactlyInAnyOrder(204, 404);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void legacyClientsRetryAndHistoricalDatabasePhotosRemainReadable() throws Exception {
        long id = register(null, staff, "SKIPPED_DISABLED");
        assertThat(register(null, staff, "SKIPPED_DISABLED")).isEqualTo(id);
        byte[] historical = {11, 22, 33};
        var oldVisit = new com.vms.entity.Visitor();
        oldVisit.setContactPerson(officer.getName());
        oldVisit.setPhotoData(historical);
        oldVisit.setPhotoContentType("image/jpeg");
        oldVisit = visits.saveAndFlush(oldVisit);
        mvc.perform(get("/api/visitors/photo/" + oldVisit.getId()).session(staff))
                .andExpect(status().isOk()).andExpect(content().bytes(historical));
    }

    @ParameterizedTest
    @ValueSource(ints = {5, 10, 20})
    void concurrentPhotoRegistrations(int concurrency) throws Exception {
        var gate = new CountDownLatch(1);
        var workers = Executors.newFixedThreadPool(concurrency);
        var monitor = Executors.newSingleThreadScheduledExecutor();
        var peakConnections = new java.util.concurrent.atomic.AtomicInteger();
        var heap = java.lang.management.ManagementFactory.getMemoryMXBean();
        var peakHeap = new java.util.concurrent.atomic.AtomicLong(heap.getHeapMemoryUsage().getUsed());
        long cpuBefore = ProcessHandle.current().info().totalCpuDuration().orElseThrow().toMillis();
        record Sample(long id, long milliseconds) {}
        int photoBytes = PhotoFixture.size();
        var staffAccounts = new java.util.ArrayList<Long>();
        try {
            for (int i = 0; i < concurrency; i++) staffAccounts.add(account("RECEPTIONIST"));
            monitor.scheduleAtFixedRate(() -> {
                peakConnections.accumulateAndGet(dataSource.getHikariPoolMXBean().getActiveConnections(), Math::max);
                peakHeap.accumulateAndGet(heap.getHeapMemoryUsage().getUsed(), Math::max);
            }, 0, 5, TimeUnit.MILLISECONDS);
            var requests = new java.util.ArrayList<java.util.concurrent.Future<Sample>>();
            for (int i = 0; i < concurrency; i++) {
                long user = staffAccounts.get(i);
                String mobile = "90000000" + String.format("%02d", i);
                requests.add(workers.submit(() -> {
                    gate.await();
                    long start = System.nanoTime();
                    byte[] body = mvc.perform(registration(UUID.randomUUID(), session(user), mobile))
                            .andExpect(status().isOk()).andExpect(header().string("X-VMS-Notification-Status", "SKIPPED_DISABLED"))
                            .andReturn().getResponse().getContentAsByteArray();
                    long id = json.readTree(body).path("id").asLong();
                    return new Sample(id, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
                }));
            }
            gate.countDown();
            var ids = new java.util.HashSet<Long>();
            var duration = new java.util.ArrayList<Long>();
            for (var request : requests) {
                var sample = request.get(30, TimeUnit.SECONDS);
                ids.add(sample.id());
                duration.add(sample.milliseconds());
            }
            long records = jdbc.sql("SELECT count(*) FROM visitors WHERE contact_person = :officer")
                    .param("officer", officer.getName()).query(Long.class).single();
            assertThat(ids).hasSize(concurrency);
            assertThat(records).isEqualTo(concurrency);
            duration.sort(Long::compare);
            long cpu = ProcessHandle.current().info().totalCpuDuration().orElseThrow().toMillis() - cpuBefore;
            System.out.printf("VMS_LOAD users=%d bytes=%d p50_ms=%d p95_ms=%d max_ms=%d failures=0 duplicates=0 peak_db=%d peak_heap_mib=%d cpu_ms=%d%n",
                    concurrency, photoBytes, duration.get((int) Math.ceil(concurrency * 0.50) - 1),
                    duration.get((int) Math.ceil(concurrency * 0.95) - 1), duration.get(concurrency - 1),
                    peakConnections.get(), peakHeap.get() / (1024 * 1024), cpu);
        } finally {
            gate.countDown();
            monitor.shutdownNow();
            workers.shutdownNow();
            users.deleteAllById(staffAccounts);
        }
    }

    private long register(UUID key, MockHttpSession user, String notificationStatus) throws Exception {
        byte[] body = mvc.perform(registration(key, user))
                .andExpect(status().isOk()).andExpect(header().string("X-VMS-Notification-Status", notificationStatus))
                .andReturn().getResponse().getContentAsByteArray();
        return json.readTree(body).path("id").asLong();
    }

    private org.springframework.test.web.servlet.RequestBuilder registration(UUID key, MockHttpSession user) {
        return registration(key, user, "9000000010");
    }

    private org.springframework.test.web.servlet.RequestBuilder registration(UUID key, MockHttpSession user, String mobile) {
        var request = multipart("/api/visitors/entry")
                        .file(PhotoFixture.upload())
                        .param("fullName", "Test visitor")
                        .param("mobileNumber", mobile).param("policeStation", "Test station")
                        .param("contactPerson", officer.getName()).param("purpose", "Test visit")
                        .param("idType", "Other").param("idProofLast4", "1234").session(user);
        if (key != null) request.param("registrationKey", key.toString());
        return request;
    }

    private void settings(boolean enabled, String provider) throws Exception {
        mvc.perform(put(SETTINGS).session(admin).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("enabled", enabled, "provider", provider))))
                .andExpect(status().isOk());
    }

    private String twilioSignature(String input) throws Exception {
        var mac = javax.crypto.Mac.getInstance("HmacSHA1");
        var utf8 = java.nio.charset.StandardCharsets.UTF_8;
        mac.init(new javax.crypto.spec.SecretKeySpec("fixture-token".getBytes(utf8), "HmacSHA1"));
        return java.util.Base64.getEncoder().encodeToString(mac.doFinal(input.getBytes(utf8)));
    }

    private long account(String role) {
        User user = new User();
        user.setUsername("whatsapp-test-" + UUID.randomUUID());
        user.setRole(role);
        user.setActive(true);
        return users.saveAndFlush(user).getId();
    }

    private MockHttpSession session(long id) {
        var session = new MockHttpSession();
        session.setAttribute(SessionAccessInterceptor.USER_ID, id);
        return session;
    }
}

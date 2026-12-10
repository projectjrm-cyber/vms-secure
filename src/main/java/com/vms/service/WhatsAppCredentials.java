package com.vms.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vms.service.WhatsAppProvider.Name;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class WhatsAppCredentials {
    private static final Map<String, String> TWILIO = Map.of(
            "accountSid", "vms.messaging.account-sid", "authToken", "vms.messaging.auth-token",
            "sender", "vms.messaging.whatsapp-number", "template", "vms.messaging.template-sid");
    private static final Map<String, String> META = Map.of(
            "accessToken", "VMS_META_ACCESS_TOKEN", "phoneId", "VMS_META_PHONE_ID",
            "businessId", "VMS_META_BUSINESS_ID", "version", "VMS_META_GRAPH_VERSION",
            "template", "VMS_META_TEMPLATE", "language", "VMS_META_LANGUAGE",
            "appSecret", "VMS_META_APP_SECRET", "verifyToken", "VMS_META_VERIFY_TOKEN");

    private final JdbcClient jdbc;
    private final ObjectMapper json;
    private final Environment env;
    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();
    private final ThreadLocal<Snapshot> scoped = new ThreadLocal<>();
    private record Snapshot(Name provider, Map<String, String> values) {}

    WhatsAppCredentials(JdbcClient jdbc, ObjectMapper json, Environment env,
                         @Value("${VMS_WHATSAPP_CONFIG_KEY:}") String encodedKey) {
        this.jdbc = jdbc;
        this.json = json;
        this.env = env;
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(encodedKey);
        } catch (IllegalArgumentException ex) {
            decoded = new byte[0];
        }
        key = decoded.length == 32 ? new SecretKeySpec(decoded, "AES") : null;
    }

    public boolean writable() { return key != null; }

    public java.util.List<String> missing(Name provider) {
        try {
            return missing(provider, current(provider));
        } catch (IllegalStateException ex) {
            return fields(provider).keySet().stream().sorted().toList();
        }
    }

    java.util.List<String> missing(Name provider, Map<String, String> values) {
        return fields(provider).keySet().stream()
                .filter(field -> values.getOrDefault(field, "").isBlank()).sorted().toList();
    }

    public Map<String, String> current(Name provider) {
        Snapshot snapshot = scoped.get();
        if (snapshot != null && snapshot.provider() == provider) return snapshot.values();
        return jdbc.sql("SELECT encrypted_config FROM whatsapp_provider_credentials WHERE provider = :provider")
                .param("provider", provider.name()).query((rs, row) -> rs.getBytes(1)).optional()
                .map(bytes -> decrypt(provider, bytes)).orElseGet(() -> defaults(provider));
    }

    Map<String, String> candidate(Name provider, Map<String, String> original, Map<String, String> changes) {
        if (!writable()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "Credential storage requires a configured encryption key.");
        Map<String, String> values = new HashMap<>(original);
        for (var entry : changes.entrySet()) {
            String value = entry.getValue();
            if (!fields(provider).containsKey(entry.getKey()) || value == null || value.length() > 4096) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid provider field.");
            }
            if (!value.isBlank()) values.put(entry.getKey(), value.strip());
        }
        if (values.values().stream().anyMatch(String::isBlank)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Fill all required provider fields.");
        }
        return Map.copyOf(values);
    }

    <T> T using(Name provider, Map<String, String> values, Supplier<T> action) {
        Snapshot previous = scoped.get();
        scoped.set(new Snapshot(provider, values));
        try {
            return action.get();
        } finally {
            if (previous == null) scoped.remove();
            else scoped.set(previous);
        }
    }

    void save(Name provider, Map<String, String> values, long actor) {
        try {
            byte[] nonce = new byte[12];
            random.nextBytes(nonce);
            byte[] encrypted = cipher(provider, Cipher.ENCRYPT_MODE, nonce).doFinal(json.writeValueAsBytes(values));
            byte[] payload = Arrays.copyOf(nonce, nonce.length + encrypted.length);
            System.arraycopy(encrypted, 0, payload, nonce.length, encrypted.length);
            jdbc.sql("""
                    INSERT INTO whatsapp_provider_credentials(provider, encrypted_config, changed_by)
                    VALUES (:provider, :payload, :actor)
                    ON CONFLICT (provider) DO UPDATE SET encrypted_config = EXCLUDED.encrypted_config,
                        changed_by = EXCLUDED.changed_by, changed_at = now()
                    """).param("provider", provider.name()).param("payload", payload).param("actor", actor).update();
        } catch (Exception ex) {
            throw new IllegalStateException("Could not store WhatsApp credentials");
        }
    }

    private Map<String, String> decrypt(Name provider, byte[] payload) {
        try {
            byte[] clear = cipher(provider, Cipher.DECRYPT_MODE, Arrays.copyOf(payload, 12))
                    .doFinal(payload, 12, payload.length - 12);
            return Map.copyOf(json.readValue(clear, new TypeReference<Map<String, String>>() {}));
        } catch (Exception ex) {
            throw new IllegalStateException("Could not read encrypted WhatsApp credentials");
        }
    }

    private Cipher cipher(Name provider, int mode, byte[] nonce) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key, new GCMParameterSpec(128, nonce));
        cipher.updateAAD(provider.name().getBytes(StandardCharsets.UTF_8));
        return cipher;
    }

    private Map<String, String> defaults(Name provider) {
        Map<String, String> result = new HashMap<>();
        fields(provider).forEach((field, property) -> result.put(field,
                env.getProperty(property, "language".equals(field) ? "en_US" : "")));
        return Map.copyOf(result);
    }

    private Map<String, String> fields(Name provider) { return provider == Name.TWILIO ? TWILIO : META; }
}

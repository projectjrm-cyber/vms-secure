package com.vms.service;

import com.vms.service.WhatsAppProvider.Name;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class WhatsAppSettings {
    private final JdbcClient jdbc;
    private final Map<Name, WhatsAppProvider> providers;
    private final OfficeVisitorAccess offices;
    private final boolean mock;

    WhatsAppSettings(JdbcClient jdbc, List<WhatsAppProvider> providers, OfficeVisitorAccess offices,
                     @Value("${vms.messaging.mock:false}") boolean mock) {
        this.jdbc = jdbc;
        this.providers = providers.stream().collect(Collectors.toMap(WhatsAppProvider::name, Function.identity()));
        this.offices = offices;
        this.mock = mock;
    }

    public record Settings(boolean enabled, Name provider) {}

    public Settings current() { return read(""); }

    Settings lockForDispatch() { return read(" FOR SHARE"); }

    public void validate(Settings next) {
        if (next == null || next.provider() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Select a WhatsApp provider");
        }
        if (!next.enabled() || mock) return;
        WhatsAppProvider provider = provider(next.provider());
        try {
            if (!provider.configured()) throw new IllegalArgumentException();
            provider.validate();
            if (provider instanceof TwilioWhatsAppProvider twilio) {
                if (offices.enabled()) {
                    for (String template : jdbc.sql("""
                            SELECT DISTINCT n.template_sid FROM office_notifications n
                            JOIN officer_tenures t ON t.id = n.officer_tenure_id
                            WHERE n.enabled AND n.verified AND t.ends_on IS NULL
                            """).query(String.class).list()) {
                        if (!template.isBlank()) {
                            twilio.validateTemplate(template);
                        } else if (!twilio.hasDefaultTemplate()) {
                            throw new IllegalArgumentException();
                        }
                    }
                } else if (!twilio.hasDefaultTemplate()) {
                    throw new IllegalArgumentException();
                }
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw invalidConfiguration();
        } catch (Exception ex) {
            throw invalidConfiguration();
        }
    }

    @Transactional
    public Settings update(Settings next, long actor) {
        Settings before = read(" FOR UPDATE");
        if (before.equals(next)) return next;
        jdbc.sql("UPDATE whatsapp_settings SET enabled = :enabled, provider = :provider WHERE id = 1")
                .param("enabled", next.enabled()).param("provider", next.provider().name()).update();
        if (!next.enabled()) {
            jdbc.sql("UPDATE whatsapp_outbox SET status = 'SKIPPED_DISABLED' WHERE status = 'QUEUED'").update();
        }
        jdbc.sql("""
                INSERT INTO whatsapp_settings_audit(old_enabled, new_enabled, old_provider, new_provider, changed_by)
                VALUES (:oldEnabled, :newEnabled, :oldProvider, :newProvider, :actor)
                """).param("oldEnabled", before.enabled()).param("newEnabled", next.enabled())
                .param("oldProvider", before.provider().name()).param("newProvider", next.provider().name())
                .param("actor", actor).update();
        return next;
    }

    WhatsAppProvider provider(Name name) { return providers.get(name); }

    boolean mock() { return mock; }

    private Settings read(String lock) {
        return jdbc.sql("SELECT enabled, provider FROM whatsapp_settings WHERE id = 1" + lock)
                .query((rs, row) -> new Settings(rs.getBoolean(1), Name.valueOf(rs.getString(2)))).single();
    }

    private ResponseStatusException invalidConfiguration() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "WhatsApp credentials or templates could not be validated. No settings were changed.");
    }
}

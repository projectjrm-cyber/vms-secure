package com.vms.config;

import com.vms.service.WhatsAppCredentials;
import com.vms.service.WhatsAppProvider.Name;
import org.springframework.context.annotation.Configuration;

@Configuration
public class TwilioConfig {
    private final WhatsAppCredentials credentials;

    public TwilioConfig(WhatsAppCredentials credentials) {
        this.credentials = credentials;
    }

    public record Values(String accountSid, String authToken, String sender, String template) {}

    public Values current() {
        var values = credentials.current(Name.TWILIO);
        return new Values(values.get("accountSid"), values.get("authToken"), values.get("sender"), values.get("template"));
    }

    public String getAuthToken() { return current().authToken(); }
}

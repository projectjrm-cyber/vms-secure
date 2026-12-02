package com.vms.config;

import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Configuration
public class TwilioConfig {

    private static final Logger logger = LoggerFactory.getLogger(TwilioConfig.class);

    @Value("${vms.messaging.account-sid}")
    private String accountSid;

    @Value("${vms.messaging.auth-token}")
    private String authToken;

    @Value("${vms.messaging.whatsapp-number}")
    private String whatsappNumber;

    @PostConstruct
    public void validateConfig() {
        if (accountSid.isBlank() && authToken.isBlank() && whatsappNumber.isBlank()) {
            logger.info("Twilio messaging is not configured.");
            return;
        }
        if (accountSid.isBlank() || accountSid.contains("your_")) {
            logger.error("❌ Twilio Account SID is missing or invalid in application.properties!");
        } else {
            logger.info("✅ Twilio Configuration loaded successfully.");
        }
    }

    // Getters
    public String getAccountSid() { return accountSid; }
    public String getAuthToken() { return authToken; }
    public String getWhatsappNumber() { return whatsappNumber; }
}
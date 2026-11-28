package com.vms.config;

import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Configuration
public class TwilioConfig {

    private static final Logger logger = LoggerFactory.getLogger(TwilioConfig.class);

    @Value("${twilio.account_sid}")
    private String accountSid;

    @Value("${twilio.auth_token}")
    private String authToken;

    @Value("${twilio.whatsapp_number}")
    private String whatsappNumber;

    @PostConstruct
    public void validateConfig() {
        if (accountSid == null || accountSid.isEmpty() || accountSid.contains("your_")) {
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
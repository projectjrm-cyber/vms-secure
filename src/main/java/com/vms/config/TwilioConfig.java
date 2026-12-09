package com.vms.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;

@Configuration
public class TwilioConfig {

    @Value("${vms.messaging.account-sid}")
    private String accountSid;

    @Value("${vms.messaging.auth-token}")
    private String authToken;

    @Value("${vms.messaging.whatsapp-number}")
    private String whatsappNumber;

    public String getAccountSid() { return accountSid; }
    public String getAuthToken() { return authToken; }
    public String getWhatsappNumber() { return whatsappNumber; }
}
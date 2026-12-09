package com.vms.service;

import com.vms.config.TwilioConfig;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class TwilioWhatsAppProvider implements WhatsAppProvider {
    private final TwilioConfig config;
    private final WhatsAppHttp http;
    private final String template;
    private final String callbackUrl;

    TwilioWhatsAppProvider(TwilioConfig config, WhatsAppHttp http,
                           @Value("${vms.messaging.template-sid:}") String template,
                           @Value("${vms.links.public-base-url}") String publicUrl) {
        this.config = config;
        this.http = http;
        this.template = template;
        callbackUrl = publicUrl.replaceFirst("/+$", "") + "/api/whatsapp/status";
    }

    public Name name() { return Name.TWILIO; }

    public boolean configured() {
        return config.getAccountSid().matches("AC[0-9a-fA-F]{32}")
                && !config.getAuthToken().isBlank()
                && config.getWhatsappNumber().matches("(whatsapp:)?[+][1-9][0-9]{7,14}");
    }

    public void validate() throws Exception {
        http.send(request(accountUrl() + ".json"));
        if (!template.isBlank()) {
            validateTemplate(template);
        }
    }

    void validateTemplate(String sid) throws Exception {
        if (!sid.matches("HX[0-9a-fA-F]{32}")) {
            throw new IllegalArgumentException("Invalid Twilio template identifier");
        }
        var approvals = http.send(request("https://content.twilio.com/v1/Content/" + sid + "/ApprovalRequests"));
        if (!"approved".equalsIgnoreCase(approvals.path("whatsapp").path("status").asText())) {
            throw new IllegalArgumentException("Twilio template is not approved for WhatsApp");
        }
    }

    boolean hasDefaultTemplate() {
        return !template.isBlank();
    }

    public String send(String recipient, String officeTemplate, List<String> variables, long jobId) throws Exception {
        String content = officeTemplate == null || officeTemplate.isBlank() ? template : officeTemplate;
        if (!content.matches("HX[0-9a-fA-F]{32}")) {
            throw new Rejected(400);
        }
        Map<String, String> values = new LinkedHashMap<>();
        for (int i = 0; i < variables.size(); i++) {
            values.put(Integer.toString(i + 1), variables.get(i));
        }
        return submit(Map.of("To", address(recipient), "From", address(config.getWhatsappNumber()),
                "ContentSid", content, "ContentVariables", http.json.writeValueAsString(values),
                "StatusCallback", callbackUrl + "?job=" + jobId));
    }

    void reply(String recipient, String body) throws Exception {
        submit(Map.of("To", address(recipient), "From", address(config.getWhatsappNumber()), "Body", body));
    }

    private String submit(Map<String, String> fields) throws Exception {
        String form = fields.entrySet().stream()
                .map(entry -> entry.getKey() + "=" + URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        return http.messageId(http.send(request(accountUrl() + "/Messages.json")
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form))).path("sid"));
    }

    private String accountUrl() {
        return "https://api.twilio.com/2010-04-01/Accounts/" + config.getAccountSid();
    }

    private HttpRequest.Builder request(String url) {
        String credentials = config.getAccountSid() + ":" + config.getAuthToken();
        return http.request(url).header("Authorization",
                "Basic " + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8)));
    }

    private static String address(String number) {
        return number.startsWith("whatsapp:") ? number : "whatsapp:" + number;
    }
}

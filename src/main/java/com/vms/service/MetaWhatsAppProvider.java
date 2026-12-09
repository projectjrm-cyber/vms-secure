package com.vms.service;

import java.net.http.HttpRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class MetaWhatsAppProvider implements WhatsAppProvider {
    private final WhatsAppHttp http;
    private final String token;
    private final String phoneId;
    private final String businessId;
    private final String version;
    private final String template;
    private final String language;
    private final String appSecret;
    private final String verifyToken;

    MetaWhatsAppProvider(WhatsAppHttp http, @Value("${VMS_META_ACCESS_TOKEN:}") String token,
                         @Value("${VMS_META_PHONE_ID:}") String phoneId,
                         @Value("${VMS_META_BUSINESS_ID:}") String businessId,
                         @Value("${VMS_META_GRAPH_VERSION:}") String version,
                         @Value("${VMS_META_TEMPLATE:}") String template,
                         @Value("${VMS_META_LANGUAGE:en_US}") String language,
                         @Value("${VMS_META_APP_SECRET:}") String appSecret,
                         @Value("${VMS_META_VERIFY_TOKEN:}") String verifyToken) {
        this.http = http;
        this.token = token;
        this.phoneId = phoneId;
        this.businessId = businessId;
        this.version = version;
        this.template = template;
        this.language = language;
        this.appSecret = appSecret;
        this.verifyToken = verifyToken;
    }

    public Name name() { return Name.META; }

    public boolean configured() {
        return !token.isBlank() && !appSecret.isBlank() && !verifyToken.isBlank()
                && phoneId.matches("[0-9]+") && businessId.matches("[0-9]+")
                && version.matches("v[0-9]+[.][0-9]+")
                && template.matches("[a-z0-9_]+") && language.matches("[a-zA-Z_]+");
    }

    public void validate() throws Exception {
        http.send(request(phoneId + "?fields=id"));
        for (var item : http.send(request(businessId + "/message_templates?name=" + template)).path("data")) {
            if (template.equals(item.path("name").asText()) && language.equals(item.path("language").asText())
                    && "APPROVED".equals(item.path("status").asText())) {
                return;
            }
        }
        throw new IllegalArgumentException("Meta template is unavailable");
    }

    public String send(String recipient, String officeTemplate, List<String> variables, long jobId) throws Exception {
        List<Map<String, Object>> components = new ArrayList<>();
        if (variables.size() > 9) {
            components.add(Map.of("type", "header", "parameters", List.of(
                    Map.of("type", "image", "image", Map.of("link", variables.get(9))))));
        }
        components.add(Map.of("type", "body", "parameters", variables.subList(0, 9).stream()
                .map(value -> Map.of("type", "text", "text", value.replaceAll("\\s+", " "))).toList()));
        List<String> actions = List.of("APPROVE", "REJECT", "MEET");
        for (int i = 0; i < actions.size(); i++) {
            components.add(Map.of("type", "button", "sub_type", "quick_reply", "index", Integer.toString(i),
                    "parameters", List.of(Map.of("type", "payload", "payload", actions.get(i) + "_" + variables.get(2)))));
        }
        var body = Map.of("messaging_product", "whatsapp", "to", recipient.substring(1), "type", "template",
                "biz_opaque_callback_data", "vms-" + jobId,
                "template", Map.of("name", template, "language", Map.of("code", language), "components", components));
        var response = http.send(request(phoneId + "/messages").header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(http.json.writeValueAsString(body))));
        return http.messageId(response.path("messages").path(0).path("id"));
    }

    public String appSecret() { return appSecret; }
    public String verifyToken() { return verifyToken; }
    public String phoneId() { return phoneId; }

    private HttpRequest.Builder request(String path) {
        return http.request("https://graph.facebook.com/" + version + "/" + path)
                .header("Authorization", "Bearer " + token);
    }
}

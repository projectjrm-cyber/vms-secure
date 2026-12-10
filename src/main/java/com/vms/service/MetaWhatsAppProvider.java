package com.vms.service;

import java.net.http.HttpRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class MetaWhatsAppProvider implements WhatsAppProvider {
    private final WhatsAppHttp http;
    private final WhatsAppCredentials credentials;

    MetaWhatsAppProvider(WhatsAppHttp http, WhatsAppCredentials credentials) {
        this.http = http;
        this.credentials = credentials;
    }

    public Name name() { return Name.META; }

    public boolean configured() {
        var values = credentials.current(Name.META);
        return !values.get("accessToken").isBlank() && !values.get("appSecret").isBlank() && !values.get("verifyToken").isBlank()
                && values.get("phoneId").matches("[0-9]+") && values.get("businessId").matches("[0-9]+")
                && values.get("version").matches("v[0-9]+[.][0-9]+")
                && values.get("template").matches("[a-z0-9_]+") && values.get("language").matches("[a-zA-Z_]+");
    }

    public void validate() throws Exception {
        var values = credentials.current(Name.META);
        http.send(request(values.get("phoneId") + "?fields=id", values));
        for (var item : http.send(request(values.get("businessId") + "/message_templates?name=" + values.get("template"), values)).path("data")) {
            if (values.get("template").equals(item.path("name").asText()) && values.get("language").equals(item.path("language").asText())
                    && "APPROVED".equals(item.path("status").asText())) {
                return;
            }
        }
        throw new IllegalArgumentException("Meta template is unavailable");
    }

    public String send(String recipient, String officeTemplate, List<String> variables, long jobId) throws Exception {
        var values = credentials.current(Name.META);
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
                "template", Map.of("name", values.get("template"), "language", Map.of("code", values.get("language")), "components", components));
        var response = http.send(request(values.get("phoneId") + "/messages", values).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(http.json.writeValueAsString(body))));
        return http.messageId(response.path("messages").path(0).path("id"));
    }


    public record Callback(String appSecret, String verifyToken, String phoneId) {}

    public Callback callback() {
        var values = credentials.current(Name.META);
        return new Callback(values.get("appSecret"), values.get("verifyToken"), values.get("phoneId"));
    }

    private HttpRequest.Builder request(String path, Map<String, String> values) {
        return http.request("https://graph.facebook.com/" + values.get("version") + "/" + path)
                .header("Authorization", "Bearer " + values.get("accessToken"));
    }
}

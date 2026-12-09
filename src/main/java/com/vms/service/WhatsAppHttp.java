package com.vms.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class WhatsAppHttp {
    final ObjectMapper json;
    private final HttpClient client;
    private final Duration timeout;

    WhatsAppHttp(ObjectMapper json, @Value("${vms.messaging.timeout-seconds:5}") long seconds) {
        this.json = json;
        timeout = Duration.ofSeconds(Math.max(1, Math.min(seconds, 20)));
        client = HttpClient.newBuilder().connectTimeout(timeout).build();
    }

    HttpRequest.Builder request(String url) {
        return HttpRequest.newBuilder(URI.create(url)).timeout(timeout);
    }

    JsonNode send(HttpRequest.Builder request) throws Exception {
        var response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new WhatsAppProvider.Rejected(response.statusCode());
        }
        return json.readTree(response.body());
    }

    String messageId(JsonNode node) throws IOException {
        if (node.isMissingNode() || node.asText().isBlank()) {
            throw new IOException("Provider did not return a message identifier");
        }
        return node.asText();
    }
}

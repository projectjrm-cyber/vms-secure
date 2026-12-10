package com.vms.controller;

import com.vms.config.SessionAccessInterceptor;
import com.vms.service.WhatsAppSettings;
import com.vms.service.WhatsAppSettings.Settings;
import com.vms.service.WhatsAppProvider.Name;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/admin/settings/whatsapp")
public class WhatsAppSettingsController {
    private final WhatsAppSettings settings;
    private final String publicUrl;

    public WhatsAppSettingsController(WhatsAppSettings settings, @Value("${vms.links.public-base-url}") String publicUrl) {
        this.settings = settings;
        this.publicUrl = publicUrl.replaceFirst("/+$", "");
    }

    @GetMapping
    public View read() {
        return view(settings.current());
    }

    @PutMapping
    public View change(@RequestBody Change input, @SessionAttribute(SessionAccessInterceptor.USER_ID) Long actor) {
        if (input.enabled() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Select Yes or No for WhatsApp notifications");
        }
        var next = new Settings(input.enabled(), input.provider());
        return view(settings.update(next, actor, input.credentials()));
    }

    private View view(Settings value) {
        return new View(value.enabled(), value.provider(), settings.credentialEditingAvailable(), publicUrl,
                settings.missingFields());
    }

    @PostMapping("/test")
    public ConnectionTest test(@RequestBody Change input) {
        return new ConnectionTest(settings.testConnection(input.provider(), input.credentials()));
    }

    public record ConnectionTest(boolean mock) {}
    public record View(boolean enabled, Name provider, boolean credentialEditingAvailable, String publicUrl,
                       java.util.Map<Name, java.util.List<String>> missingFields) {}
    public record Change(Boolean enabled, Name provider, java.util.Map<String, String> credentials) {}
}

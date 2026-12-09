package com.vms.controller;

import com.vms.config.SessionAccessInterceptor;
import com.vms.service.WhatsAppSettings;
import com.vms.service.WhatsAppSettings.Settings;
import com.vms.service.WhatsAppProvider.Name;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/admin/settings/whatsapp")
public class WhatsAppSettingsController {
    private final WhatsAppSettings settings;

    public WhatsAppSettingsController(WhatsAppSettings settings) {
        this.settings = settings;
    }

    @GetMapping
    public Settings read() {
        return settings.current();
    }

    @PutMapping
    public Settings change(@RequestBody Change input, @SessionAttribute(SessionAccessInterceptor.USER_ID) Long actor) {
        if (input.enabled() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Select Yes or No for WhatsApp notifications");
        }
        var next = new Settings(input.enabled(), input.provider());
        settings.validate(next);
        return settings.update(next, actor);
    }

    public record Change(Boolean enabled, Name provider) {}
}

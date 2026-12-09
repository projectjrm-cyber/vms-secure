package com.vms.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class MvcConfig implements WebMvcConfigurer {
    private final SessionAccessInterceptor sessionAccess;

    public MvcConfig(SessionAccessInterceptor sessionAccess) {
        this.sessionAccess = sessionAccess;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(sessionAccess)
                .addPathPatterns("/api/visitors/**", "/api/officers/**", "/api/admin/**", "/api/offices/**", "/api/reporting/**");
    }
}

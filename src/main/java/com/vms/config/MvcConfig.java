package com.vms.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.nio.file.Path;
import java.nio.file.Paths;

@Configuration
public class MvcConfig implements WebMvcConfigurer {

    private final SessionAccessInterceptor sessionAccess;

    public MvcConfig(SessionAccessInterceptor sessionAccess) {
        this.sessionAccess = sessionAccess;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(sessionAccess)
                .addPathPatterns("/api/visitors/**", "/api/officers/**", "/api/admin/**", "/api/offices/**", "/api/reporting/**", "/visitor-data/**");
    }

    // 1. Point this exactly to the 'photos' sub-folder
    @Value("${file.upload-dir:E:/VMS/visitor-data/photos/}")
    private String uploadDir;

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        Path path = Paths.get(uploadDir);
        String absolutePath = path.toFile().getAbsolutePath();

        // Standardize the path for Windows
        if (!absolutePath.endsWith("/") && !absolutePath.endsWith("\\")) {
            absolutePath += "/";
        }

        // 2. Map /visitor-data/** to the 'photos' folder
        // This ensures the URL '.../visitor-data/Photo.jpg' works!
        registry.addResourceHandler("/visitor-data/**")
                .addResourceLocations("file:///" + absolutePath)
                .setCachePeriod(0);

        // This will show you exactly what is happening in your logs
        System.out.println("VMS FINAL FIX: Web /visitor-data/ is now linked to " + absolutePath);
    }
}
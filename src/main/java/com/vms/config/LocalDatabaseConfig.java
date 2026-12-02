package com.vms.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.jdbc.JdbcConnectionDetails;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration(proxyBeanMethods = false)
@Profile("local")
class LocalDatabaseConfig {

    @Bean
    JdbcConnectionDetails localConnectionDetails(
            @Value("${vms.local.datasource.url}") String url,
            @Value("${vms.local.datasource.username}") String username,
            @Value("${vms.local.datasource.password}") String password) {
        return new LocalConnectionDetails(url, username, password);
    }

    private record LocalConnectionDetails(String getJdbcUrl, String getUsername, String getPassword)
            implements JdbcConnectionDetails {
    }
}

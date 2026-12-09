package com.vms.config;

import java.net.URI;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;

/** Checks the effective configuration before Flyway or any AWS client can start. */
public class EnvironmentValidation implements EnvironmentPostProcessor, Ordered {
    @Override
    public int getOrder() { return Ordered.LOWEST_PRECEDENCE; }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment env, SpringApplication application) {
        boolean local = env.matchesProfiles("local");
        boolean prod = env.matchesProfiles("prod");
        if (local == prod || env.matchesProfiles("render")) {
            throw new IllegalStateException("Select one environment profile: local or prod");
        }
        String url = env.getProperty("spring.datasource.url", "");
        if (!env.getProperty("spring.datasource.hikari.jdbc-url", "").isBlank()
                || !env.getProperty("spring.datasource.jndi-name", "").isBlank()) {
            throw new IllegalStateException("Configure PostgreSQL through spring.datasource.url");
        }
        if (!env.getProperty("spring.flyway.url", "").isBlank()
                || !env.getProperty("spring.flyway.clean-disabled", Boolean.class, true)
                || !env.getProperty("spring.flyway.enabled", Boolean.class, true)
                || !"validate".equals(env.getProperty("spring.jpa.hibernate.ddl-auto"))
                || !"never".equals(env.getProperty("spring.sql.init.mode"))) {
            throw new IllegalStateException("Use the shared PostgreSQL datasource with Flyway validation and SQL initialization disabled");
        }
        if (local) {
            if (!url.matches("jdbc:postgresql://(localhost|127[.]0[.]0[.]1|\\[::1\\]|db):[0-9]{1,5}/[a-zA-Z0-9_]+")) {
                throw new IllegalStateException("Local PostgreSQL must use loopback or the Compose db service");
            }
            return;
        }
        if (!url.startsWith("jdbc:postgresql://") || url.contains("visitor_management_local")) {
            throw new IllegalStateException("Production requires an explicit PostgreSQL datasource");
        }
        require(env, "spring.datasource.username");
        require(env, "spring.datasource.password");
        String region = require(env, "vms.storage.region");
        String bucket = require(env, "vms.storage.bucket");
        if (!region.matches("[a-z]{2}(-[a-z0-9]+)+-[0-9]+")
                || !bucket.matches("[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]")) {
            throw new IllegalStateException("Configure a valid AWS region and S3 bucket");
        }
        try {
            URI base = URI.create(require(env, "vms.links.public-base-url"));
            if (!"https".equals(base.getScheme()) || base.getHost() == null || base.getUserInfo() != null
                    || base.getQuery() != null || base.getFragment() != null) throw new IllegalArgumentException();
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException("Production requires a valid public HTTPS application URL");
        }
    }

    private String require(ConfigurableEnvironment env, String property) {
        String value = env.getProperty(property, "");
        if (value.isBlank()) throw new IllegalStateException("Missing required production setting: " + property);
        return value;
    }
}

package com.vms.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EnvironmentValidationTests {
    private final EnvironmentValidation validation = new EnvironmentValidation();

    @Test
    void localRejectsRemotePostgresBeforeMigration() {
        var environment = new MockEnvironment().withProperty("spring.datasource.url", "jdbc:postgresql://remote.example:5432/vms")
                .withProperty("spring.jpa.hibernate.ddl-auto", "validate")
                .withProperty("spring.sql.init.mode", "never");
        environment.setActiveProfiles("local");
        assertThatThrownBy(() -> validation.postProcessEnvironment(environment, null))
                .hasMessageContaining("Local PostgreSQL");
        environment.setProperty("spring.datasource.url", "jdbc:postgresql://db:5432/visitor_management_local");
        validation.postProcessEnvironment(environment, null);
    }

    @Test
    void productionRequiresStorageButNoWhatsAppSecrets() {
        var environment = new MockEnvironment()
                .withProperty("spring.datasource.url", "jdbc:postgresql://db.example:5432/vms")
                .withProperty("spring.datasource.username", "fixture")
                .withProperty("spring.datasource.password", "fixture")
                .withProperty("spring.jpa.hibernate.ddl-auto", "validate")
                .withProperty("spring.sql.init.mode", "never")
                .withProperty("vms.links.public-base-url", "https://vms.example");
        environment.setActiveProfiles("prod");
        assertThatThrownBy(() -> validation.postProcessEnvironment(environment, null))
                .hasMessageContaining("vms.storage.region");
        environment.setProperty("vms.storage.region", "ap-south-1");
        assertThatThrownBy(() -> validation.postProcessEnvironment(environment, null))
                .hasMessageContaining("vms.storage.bucket");
        environment.setProperty("vms.storage.bucket", "fixture-vms");
        validation.postProcessEnvironment(environment, null);
        environment.setProperty("spring.flyway.clean-disabled", "false");
        assertThatThrownBy(() -> validation.postProcessEnvironment(environment, null))
                .hasMessageContaining("Flyway validation");
    }
}

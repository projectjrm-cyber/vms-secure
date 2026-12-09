package com.vms.config;

import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

@Configuration(proxyBeanMethods = false)
@Profile("prod")
class S3Configuration {
    @Bean
    S3Client s3Client(@Value("${vms.storage.region}") String region) {
        return S3Client.builder().region(Region.of(region))
                .overrideConfiguration(config -> config.apiCallAttemptTimeout(Duration.ofSeconds(5))
                        .apiCallTimeout(Duration.ofSeconds(12))).build();
    }

    @Bean
    S3Presigner s3Presigner(@Value("${vms.storage.region}") String region) {
        return S3Presigner.builder().region(Region.of(region)).build();
    }
}

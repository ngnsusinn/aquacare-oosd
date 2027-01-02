package com.aquacare.identity;

import com.aquacare.identity.infrastructure.IdentityOutboxProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Entry point for svc-identity (identity_schema).
 */
@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(IdentityOutboxProperties.class)
public class IdentityApplication {

  public static void main(final String[] args) {
    SpringApplication.run(IdentityApplication.class, args);
  }
}

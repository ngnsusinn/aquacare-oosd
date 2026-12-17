package com.aquacare.common.config;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/**
 * Maps optional non-blank OOP-3 Flyway environment variables (FLYWAY_URL, FLYWAY_USER,
 * FLYWAY_PASSWORD) to Spring Boot's spring.flyway.* properties. When omitted or blank, Spring Boot
 * falls back cleanly to the primary DataSource credentials of the service.
 */
public class FlywayEnvEnvironmentPostProcessor implements EnvironmentPostProcessor {

  private static final String PROPERTY_SOURCE_NAME = "aquacareFlywayEnvDefaults";

  @Override
  public void postProcessEnvironment(
      final ConfigurableEnvironment environment,
      final SpringApplication application) {
    final Map<String, Object> overrides = new LinkedHashMap<>();
    mapIfNonBlank(environment, "FLYWAY_URL", "spring.flyway.url", overrides);
    mapIfNonBlank(environment, "FLYWAY_USER", "spring.flyway.user", overrides);
    mapIfNonBlank(environment, "FLYWAY_PASSWORD", "spring.flyway.password", overrides);

    if (!overrides.isEmpty()) {
      environment
          .getPropertySources()
          .addFirst(new MapPropertySource(PROPERTY_SOURCE_NAME, overrides));
    }
  }

  private void mapIfNonBlank(
      final ConfigurableEnvironment environment,
      final String envKey,
      final String targetProperty,
      final Map<String, Object> overrides) {
    final String value = environment.getProperty(envKey);
    if (value != null && !value.isBlank()) {
      overrides.put(targetProperty, value.trim());
    }
  }
}

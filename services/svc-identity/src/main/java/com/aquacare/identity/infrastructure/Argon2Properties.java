package com.aquacare.identity.infrastructure;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Argon2id hashing and concurrency guard properties (tuned for -Xmx256m containers).
 */
@ConfigurationProperties(prefix = "aquacare.security.argon2")
public record Argon2Properties(
    int saltLength,
    int hashLength,
    int parallelism,
    int memoryKb,
    int iterations,
    int maxConcurrentHashes) {}

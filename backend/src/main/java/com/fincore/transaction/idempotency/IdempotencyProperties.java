package com.fincore.transaction.idempotency;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "fincore.idempotency")
public record IdempotencyProperties(
        long processingTtlSeconds,
        long completedTtlSeconds) {
}

package com.fincore.common.ratelimit;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "fincore.rate-limit")
public record RateLimitProperties(int maxRequests, long windowSeconds) {
}

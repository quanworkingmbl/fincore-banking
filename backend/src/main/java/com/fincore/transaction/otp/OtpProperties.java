package com.fincore.transaction.otp;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "fincore.otp")
public record OtpProperties(
        long ttlSeconds,
        int maxAttempts,
        String secret,
        boolean mailEnabled,
        String fromEmail) {
}

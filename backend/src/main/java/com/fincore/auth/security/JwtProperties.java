package com.fincore.auth.security;

import org.springframework.boot.context.properties.ConfigurationProperties;
import java.time.Duration;

@ConfigurationProperties(prefix = "fincore.jwt")
public record JwtProperties(String secret, Duration accessTtl, Duration refreshTtl) {
}

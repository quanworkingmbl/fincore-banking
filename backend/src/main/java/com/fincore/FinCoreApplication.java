package com.fincore;

import com.fincore.common.ratelimit.RateLimitProperties;
import com.fincore.transaction.config.TransactionProperties;
import com.fincore.transaction.idempotency.IdempotencyProperties;
import com.fincore.transaction.otp.OtpProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties({
        TransactionProperties.class,
        RateLimitProperties.class,
        IdempotencyProperties.class,
        OtpProperties.class
})
public class FinCoreApplication {
    public static void main(String[] args) {
        SpringApplication.run(FinCoreApplication.class, args);
    }
}

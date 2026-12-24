package com.fincore.transaction.config;

import java.math.BigDecimal;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "fincore.transaction")
public record TransactionProperties(
        BigDecimal maxDepositAmount,
        BigDecimal maxWithdrawAmount,
        BigDecimal maxTransferAmount) {
}

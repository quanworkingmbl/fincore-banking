package com.fincore.transaction.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record TransactionResponse(
        UUID transactionId,
        String referenceCode,
        String type,
        String status,
        BigDecimal amount,
        String currency,
        BigDecimal balanceAfter,
        Instant createdAt) {
}

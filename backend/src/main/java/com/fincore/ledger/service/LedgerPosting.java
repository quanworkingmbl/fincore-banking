package com.fincore.ledger.service;

import com.fincore.ledger.entity.LedgerSide;
import java.math.BigDecimal;
import java.util.UUID;

public record LedgerPosting(
        UUID ledgerAccountId,
        LedgerSide side,
        BigDecimal amount,
        String currency,
        BigDecimal balanceAfter) {
}

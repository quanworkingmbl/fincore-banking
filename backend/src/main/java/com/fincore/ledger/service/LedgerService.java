package com.fincore.ledger.service;

import com.fincore.common.exception.AppException;
import com.fincore.common.exception.ErrorCode;
import com.fincore.ledger.entity.LedgerEntry;
import com.fincore.ledger.entity.LedgerSide;
import com.fincore.ledger.repository.LedgerEntryRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class LedgerService {

    private final LedgerEntryRepository ledgerEntryRepository;

    /**
     * Ghi bút toán kép (append-only) trong transaction hiện tại của caller.
     * Bắt buộc tối thiểu 2 bút toán, cùng currency, amount nguyên dương và tổng DEBIT = tổng CREDIT.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<LedgerEntry> postEntries(UUID transactionId, List<LedgerPosting> postings) {
        if (transactionId == null || postings == null || postings.size() < 2) {
            throw new AppException(ErrorCode.INTERNAL_ERROR,
                    "Giao dịch phải có tối thiểu 2 bút toán sổ cái");
        }

        String currency = null;
        BigDecimal debitSum = BigDecimal.ZERO;
        BigDecimal creditSum = BigDecimal.ZERO;
        List<LedgerEntry> entries = new ArrayList<>(postings.size());

        for (LedgerPosting p : postings) {
            if (p == null || p.ledgerAccountId() == null || p.side() == null || p.currency() == null) {
                throw new AppException(ErrorCode.INTERNAL_ERROR, "Thông tin bút toán không hợp lệ");
            }
            if (currency == null) {
                currency = p.currency();
            } else if (!currency.equals(p.currency())) {
                throw new AppException(ErrorCode.INTERNAL_ERROR,
                        "Tất cả bút toán của một giao dịch phải cùng loại tiền tệ");
            }

            BigDecimal amount = normalizePositiveVnd(p.amount());
            BigDecimal balanceAfter = p.balanceAfter() == null
                    ? null
                    : normalizeNonNegativeVnd(p.balanceAfter());

            if (p.side() == LedgerSide.DEBIT) {
                debitSum = debitSum.add(amount);
            } else {
                creditSum = creditSum.add(amount);
            }

            entries.add(new LedgerEntry(transactionId, p.ledgerAccountId(), p.side(),
                    amount, currency, balanceAfter));
        }

        if (debitSum.compareTo(creditSum) != 0) {
            throw new AppException(ErrorCode.INTERNAL_ERROR,
                    "Sổ cái không cân: tổng DEBIT phải bằng tổng CREDIT");
        }

        return ledgerEntryRepository.saveAll(entries);
    }

    private BigDecimal normalizePositiveVnd(BigDecimal value) {
        if (value == null || value.compareTo(BigDecimal.ZERO) <= 0
                || value.stripTrailingZeros().scale() > 0) {
            throw new AppException(ErrorCode.INTERNAL_ERROR, "Số tiền bút toán phải là số nguyên dương");
        }
        return value.setScale(0, RoundingMode.UNNECESSARY);
    }

    private BigDecimal normalizeNonNegativeVnd(BigDecimal value) {
        if (value.compareTo(BigDecimal.ZERO) < 0 || value.stripTrailingZeros().scale() > 0) {
            throw new AppException(ErrorCode.INTERNAL_ERROR, "Số dư sau giao dịch không hợp lệ");
        }
        return value.setScale(0, RoundingMode.UNNECESSARY);
    }
}

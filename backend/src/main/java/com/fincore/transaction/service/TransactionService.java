package com.fincore.transaction.service;

import com.fincore.common.exception.AppException;
import com.fincore.common.exception.ErrorCode;
import com.fincore.ledger.entity.LedgerSide;
import com.fincore.ledger.service.LedgerAccountService;
import com.fincore.ledger.service.LedgerPosting;
import com.fincore.ledger.service.LedgerService;
import com.fincore.transaction.config.TransactionProperties;
import com.fincore.transaction.dto.DepositRequest;
import com.fincore.transaction.dto.TransactionResponse;
import com.fincore.transaction.dto.TransferRequest;
import com.fincore.transaction.dto.WithdrawRequest;
import com.fincore.transaction.entity.Transaction;
import com.fincore.transaction.repository.TransactionRepository;
import com.fincore.wallet.entity.Wallet;
import com.fincore.wallet.service.LockedWalletPair;
import com.fincore.wallet.service.WalletService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class TransactionService {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final char[] REF_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789".toCharArray();
    private static final DateTimeFormatter REF_DATE =
            DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC);

    private final TransactionRepository transactionRepository;
    private final WalletService walletService;
    private final LedgerService ledgerService;
    private final LedgerAccountService ledgerAccountService;
    private final TransactionProperties transactionProperties;

    @Transactional
    public TransactionResponse deposit(UUID userId, DepositRequest req) {
        BigDecimal amount = normalizeAndValidateDepositAmount(req.amount());
        UUID walletId = walletService.getWalletIdByUserId(userId);
        Wallet wallet = walletService.lockWalletForUpdate(walletId);
        wallet.ensureActive("Ví đang bị khóa, không thể nạp tiền");

        wallet.credit(amount);

        Transaction tx = transactionRepository.saveAndFlush(
                Transaction.deposit(generateReferenceCode(), wallet.getId(), amount,
                        wallet.getCurrency(), normalizeDescription(req.description())));

        UUID clearingAccountId = ledgerAccountService.getExternalClearingAccountId();
        ledgerService.postEntries(tx.getId(), List.of(
                new LedgerPosting(clearingAccountId, LedgerSide.DEBIT, amount, wallet.getCurrency(), null),
                new LedgerPosting(wallet.getLedgerAccountId(), LedgerSide.CREDIT, amount,
                        wallet.getCurrency(), wallet.getBalance())
        ));

        return toResponse(tx, wallet.getBalance());
    }

    @Transactional
    public TransactionResponse withdraw(UUID userId, WithdrawRequest req) {
        BigDecimal amount = normalizeAndValidateWithdrawAmount(req.amount());
        UUID walletId = walletService.getWalletIdByUserId(userId);
        Wallet wallet = walletService.lockWalletForUpdate(walletId);
        wallet.ensureActive("Ví đang bị khóa, không thể rút tiền");

        wallet.debit(amount);

        Transaction tx = transactionRepository.saveAndFlush(
                Transaction.withdraw(generateReferenceCode(), wallet.getId(), amount,
                        wallet.getCurrency(), normalizeDescription(req.description())));

        UUID clearingAccountId = ledgerAccountService.getExternalClearingAccountId();
        ledgerService.postEntries(tx.getId(), List.of(
                new LedgerPosting(wallet.getLedgerAccountId(), LedgerSide.DEBIT, amount,
                        wallet.getCurrency(), wallet.getBalance()),
                new LedgerPosting(clearingAccountId, LedgerSide.CREDIT, amount, wallet.getCurrency(), null)
        ));

        return toResponse(tx, wallet.getBalance());
    }

    @Transactional
    public TransactionResponse transfer(UUID userId, TransferRequest req) {
        BigDecimal amount = normalizeAndValidateTransferAmount(req.amount());
        UUID fromWalletId = walletService.getWalletIdByUserId(userId);
        UUID toWalletId = walletService.getWalletIdByAccountNumber(req.toAccountNumber());
        if (fromWalletId.equals(toWalletId)) {
            throw new AppException(ErrorCode.SELF_TRANSFER_NOT_ALLOWED);
        }

        LockedWalletPair pair = walletService.lockTwoWalletsInOrder(fromWalletId, toWalletId);
        Wallet from = pair.first();
        Wallet to = pair.second();

        from.ensureActive("Ví gửi đang bị khóa");
        to.ensureActive("Ví nhận đang bị khóa");

        from.debit(amount);
        to.credit(amount);

        Transaction tx = transactionRepository.saveAndFlush(
                Transaction.transfer(generateReferenceCode(), from.getId(), to.getId(), amount,
                        from.getCurrency(), normalizeDescription(req.description())));

        ledgerService.postEntries(tx.getId(), List.of(
                new LedgerPosting(from.getLedgerAccountId(), LedgerSide.DEBIT, amount,
                        from.getCurrency(), from.getBalance()),
                new LedgerPosting(to.getLedgerAccountId(), LedgerSide.CREDIT, amount,
                        to.getCurrency(), to.getBalance())
        ));

        return toResponse(tx, from.getBalance());
    }

    private TransactionResponse toResponse(Transaction tx, BigDecimal balanceAfter) {
        return new TransactionResponse(
                tx.getId(),
                tx.getReferenceCode(),
                tx.getType().name(),
                tx.getStatus().name(),
                tx.getAmount(),
                tx.getCurrency(),
                balanceAfter,
                tx.getCreatedAt());
    }

    public BigDecimal normalizeAndValidateDepositAmount(BigDecimal raw) {
        return normalizeAndValidateAmount(raw, transactionProperties.maxDepositAmount());
    }

    public BigDecimal normalizeAndValidateWithdrawAmount(BigDecimal raw) {
        return normalizeAndValidateAmount(raw, transactionProperties.maxWithdrawAmount());
    }

    public BigDecimal normalizeAndValidateTransferAmount(BigDecimal raw) {
        return normalizeAndValidateAmount(raw, transactionProperties.maxTransferAmount());
    }

    public String normalizeDescription(String description) {
        if (description == null) {
            return null;
        }
        String trimmed = description.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private BigDecimal normalizeAndValidateAmount(BigDecimal raw, BigDecimal maxLimit) {
        if (raw == null || raw.compareTo(BigDecimal.ZERO) <= 0
                || raw.stripTrailingZeros().scale() > 0) {
            throw new AppException(ErrorCode.VALIDATION_ERROR, "Số tiền VND phải là số nguyên dương");
        }
        BigDecimal normalized = raw.setScale(0, RoundingMode.UNNECESSARY);
        if (maxLimit != null && normalized.compareTo(maxLimit) > 0) {
            throw new AppException(ErrorCode.VALIDATION_ERROR,
                    "Số tiền vượt quá hạn mức cho phép (" + maxLimit.toPlainString() + " VND)");
        }
        return normalized;
    }

    private String generateReferenceCode() {
        StringBuilder sb = new StringBuilder(23);
        sb.append("FC").append(REF_DATE.format(Instant.now())).append('-');
        for (int i = 0; i < 12; i++) {
            sb.append(REF_CHARS[RANDOM.nextInt(REF_CHARS.length)]);
        }
        return sb.toString();
    }
}

package com.fincore.transaction.service;

import com.fincore.common.ratelimit.RateLimitService;
import com.fincore.transaction.dto.DepositRequest;
import com.fincore.transaction.dto.OtpChallengeRequest;
import com.fincore.transaction.dto.OtpChallengeResponse;
import com.fincore.transaction.dto.TransactionResponse;
import com.fincore.transaction.dto.TransferRequest;
import com.fincore.transaction.dto.WithdrawRequest;
import com.fincore.transaction.idempotency.IdempotencyOperation;
import com.fincore.transaction.idempotency.IdempotencyService;
import com.fincore.transaction.idempotency.IdempotencyService.RedisAcquireResult;
import com.fincore.transaction.otp.OtpService;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * Điều phối rate limit, idempotency (Redis fast path + DB-first), OTP challenge và transaction DB.
 * Không đặt @Transactional ở lớp ngoài để tránh giữ kết nối DB trong khi gọi Redis/SMTP.
 */
@Service
@RequiredArgsConstructor
public class TransactionOrchestrator {

    private static final String DEFAULT_CURRENCY = "VND";

    private final RateLimitService rateLimitService;
    private final IdempotencyService idempotencyService;
    private final OtpService otpService;
    private final TransactionService transactionService;

    public OtpChallengeResponse createTransferOtpChallenge(UUID userId, OtpChallengeRequest req) {
        rateLimitService.checkLimit("otp-challenge", userId);
        BigDecimal amount = transactionService.normalizeAndValidateTransferAmount(req.amount());
        return otpService.createChallenge(userId, req.toAccountNumber(), amount);
    }

    public TransactionResponse deposit(UUID userId, String idempotencyKey, DepositRequest req) {
        rateLimitService.checkLimit("deposit", userId);
        BigDecimal amount = transactionService.normalizeAndValidateDepositAmount(req.amount());
        String desc = transactionService.normalizeDescription(req.description());
        String trimmedKey = idempotencyKey.trim();
        String hash = idempotencyService.computeRequestHash(
                IdempotencyOperation.DEPOSIT, null, amount, DEFAULT_CURRENCY, desc);

        return executeIdempotent(userId, IdempotencyOperation.DEPOSIT, trimmedKey, hash,
                null, () -> transactionService.deposit(userId, req));
    }

    public TransactionResponse withdraw(UUID userId, String idempotencyKey, WithdrawRequest req) {
        rateLimitService.checkLimit("withdraw", userId);
        BigDecimal amount = transactionService.normalizeAndValidateWithdrawAmount(req.amount());
        String desc = transactionService.normalizeDescription(req.description());
        String trimmedKey = idempotencyKey.trim();
        String hash = idempotencyService.computeRequestHash(
                IdempotencyOperation.WITHDRAW, null, amount, DEFAULT_CURRENCY, desc);

        return executeIdempotent(userId, IdempotencyOperation.WITHDRAW, trimmedKey, hash,
                null, () -> transactionService.withdraw(userId, req));
    }

    public TransactionResponse transfer(UUID userId, String idempotencyKey, TransferRequest req) {
        rateLimitService.checkLimit("transfer", userId);
        BigDecimal amount = transactionService.normalizeAndValidateTransferAmount(req.amount());
        String desc = transactionService.normalizeDescription(req.description());
        String trimmedKey = idempotencyKey.trim();
        String hash = idempotencyService.computeRequestHash(
                IdempotencyOperation.TRANSFER, req.toAccountNumber(), amount, DEFAULT_CURRENCY, desc);

        return executeIdempotent(userId, IdempotencyOperation.TRANSFER, trimmedKey, hash,
                () -> otpService.verifyAndConsume(
                        userId, req.challengeId(), req.otp(), req.toAccountNumber(), amount),
                () -> transactionService.transfer(userId, req));
    }

    private TransactionResponse executeIdempotent(UUID userId, IdempotencyOperation op,
                                                  String trimmedKey, String hash,
                                                  Runnable preCommitVerification,
                                                  Supplier<TransactionResponse> action) {
        RedisAcquireResult redisResult =
                idempotencyService.tryAcquireRedisOrGetCached(userId, op, trimmedKey, hash);
        if (redisResult.cachedResponse() != null) {
            return redisResult.cachedResponse();
        }

        String lockToken = redisResult.lockToken();
        try {
            Optional<TransactionResponse> existingDb =
                    idempotencyService.findExistingInDb(userId, op, trimmedKey, hash);
            if (existingDb.isPresent()) {
                TransactionResponse cached = existingDb.get();
                idempotencyService.cacheCompletedInRedis(userId, op, trimmedKey, hash, cached);
                return cached;
            }

            if (preCommitVerification != null) {
                preCommitVerification.run();
            }

            TransactionResponse response =
                    idempotencyService.executeInTransaction(userId, op, trimmedKey, hash, action);
            idempotencyService.cacheCompletedInRedis(userId, op, trimmedKey, hash, response);
            return response;
        } catch (Throwable t) {
            idempotencyService.releaseRedisProcessingLock(userId, op, trimmedKey, lockToken);
            throw t;
        }
    }
}

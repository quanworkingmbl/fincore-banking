package com.fincore.transaction.idempotency;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fincore.common.exception.AppException;
import com.fincore.common.exception.ErrorCode;
import com.fincore.transaction.dto.TransactionResponse;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class IdempotencyService {

    private static final String KEY_PREFIX = "idem:";
    private static final DefaultRedisScript<Long> RELEASE_PROCESSING_SCRIPT = createReleaseScript();

    private final IdempotencyRecordRepository repository;
    private final StringRedisTemplate redisTemplate;
    private final IdempotencyProperties properties;
    private final ObjectMapper objectMapper;

    public record CachedIdempotency(
            String status,
            String requestHash,
            String lockToken,
            TransactionResponse response) {
    }

    public record RedisAcquireResult(TransactionResponse cachedResponse, String lockToken) {
        public static RedisAcquireResult acquired(String lockToken) {
            return new RedisAcquireResult(null, lockToken);
        }

        public static RedisAcquireResult completed(TransactionResponse response) {
            return new RedisAcquireResult(response, null);
        }

        public static RedisAcquireResult bypassed() {
            return new RedisAcquireResult(null, null);
        }
    }

    /**
     * Tính hash chuẩn hóa cho request (không gồm OTP/challengeId).
     */
    public String computeRequestHash(IdempotencyOperation op, String toAccountNumber,
                                     BigDecimal normalizedAmount, String currency,
                                     String normalizedDescription) {
        String receiver = toAccountNumber == null ? "" : toAccountNumber.trim();
        String desc = normalizedDescription == null ? "" : normalizedDescription;
        String canonical = op.name() + "|" + receiver + "|" + normalizedAmount.toPlainString()
                + "|" + currency + "|" + desc;
        return sha256Hex(canonical);
    }

    public RedisAcquireResult tryAcquireRedisOrGetCached(UUID userId, IdempotencyOperation op,
                                                         String key, String requestHash) {
        String redisKey = buildRedisKey(userId, op, key);
        String lockToken = UUID.randomUUID().toString();
        String processingJson = serialize(new CachedIdempotency(
                IdempotencyStatus.PROCESSING.name(), requestHash, lockToken, null));

        try {
            Boolean acquired = redisTemplate.opsForValue().setIfAbsent(
                    redisKey, processingJson, Duration.ofSeconds(properties.processingTtlSeconds()));
            if (Boolean.TRUE.equals(acquired)) {
                return RedisAcquireResult.acquired(lockToken);
            }

            String existingJson = redisTemplate.opsForValue().get(redisKey);
            if (existingJson == null) {
                return RedisAcquireResult.bypassed();
            }
            CachedIdempotency cached = deserializeCached(existingJson);
            if (!requestHash.equals(cached.requestHash())) {
                throw new AppException(ErrorCode.IDEMPOTENCY_KEY_CONFLICT);
            }
            if (IdempotencyStatus.COMPLETED.name().equals(cached.status()) && cached.response() != null) {
                return RedisAcquireResult.completed(cached.response());
            }
            throw new AppException(ErrorCode.DUPLICATE_REQUEST_IN_PROGRESS);
        } catch (DataAccessException ex) {
            log.warn("Redis không khả dụng cho idempotency fast path, fallback DB: {}", ex.getMessage());
            return RedisAcquireResult.bypassed();
        }
    }

    @Transactional(readOnly = true)
    public Optional<TransactionResponse> findExistingInDb(UUID userId, IdempotencyOperation op,
                                                          String key, String requestHash) {
        Optional<IdempotencyRecord> existingOpt =
                repository.findByUserIdAndOperationAndIdempotencyKey(userId, op, key);
        if (existingOpt.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(resolveExistingRecord(existingOpt.get(), requestHash));
    }

    @Transactional
    public TransactionResponse executeInTransaction(UUID userId, IdempotencyOperation op,
                                                    String key, String requestHash,
                                                    Supplier<TransactionResponse> action) {
        UUID recordId = UUID.randomUUID();
        int inserted = repository.insertProcessingIfAbsent(recordId, userId, op.name(), key, requestHash);
        if (inserted == 0) {
            IdempotencyRecord existing = repository
                    .findByUserIdAndOperationAndIdempotencyKey(userId, op, key)
                    .orElseThrow(() -> new AppException(ErrorCode.DUPLICATE_REQUEST_IN_PROGRESS));
            return resolveExistingRecord(existing, requestHash);
        }

        TransactionResponse response = action.get();
        repository.markCompleted(recordId, response.transactionId(), 200, serialize(response));
        return response;
    }

    public void cacheCompletedInRedis(UUID userId, IdempotencyOperation op,
                                      String key, String requestHash, TransactionResponse response) {
        String redisKey = buildRedisKey(userId, op, key);
        String completedJson = serialize(new CachedIdempotency(
                IdempotencyStatus.COMPLETED.name(), requestHash, null, response));
        try {
            redisTemplate.opsForValue().set(
                    redisKey, completedJson, Duration.ofSeconds(properties.completedTtlSeconds()));
        } catch (DataAccessException ex) {
            log.warn("Không thể lưu cache idempotency COMPLETED lên Redis: {}", ex.getMessage());
        }
    }

    public void releaseRedisProcessingLock(UUID userId, IdempotencyOperation op,
                                           String key, String lockToken) {
        if (lockToken == null) {
            return;
        }
        String redisKey = buildRedisKey(userId, op, key);
        try {
            redisTemplate.execute(RELEASE_PROCESSING_SCRIPT, List.of(redisKey), lockToken);
        } catch (DataAccessException ex) {
            log.warn("Không thể giải phóng lock PROCESSING trên Redis: {}", ex.getMessage());
        }
    }

    private TransactionResponse resolveExistingRecord(IdempotencyRecord record, String requestHash) {
        if (!requestHash.equals(record.getRequestHash())) {
            throw new AppException(ErrorCode.IDEMPOTENCY_KEY_CONFLICT);
        }
        if (record.getStatus() == IdempotencyStatus.COMPLETED && record.getResponseBody() != null) {
            return deserializeResponse(record.getResponseBody());
        }
        throw new AppException(ErrorCode.DUPLICATE_REQUEST_IN_PROGRESS);
    }

    private String buildRedisKey(UUID userId, IdempotencyOperation op, String key) {
        return KEY_PREFIX + userId + ":" + op.name() + ":" + key;
    }

    private String serialize(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Không thể tuần tự hóa dữ liệu idempotency", e);
        }
    }

    private CachedIdempotency deserializeCached(String json) {
        try {
            return objectMapper.readValue(json, CachedIdempotency.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Không thể giải mã cache idempotency", e);
        }
    }

    private TransactionResponse deserializeResponse(JsonNode node) {
        try {
            return objectMapper.treeToValue(node, TransactionResponse.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Không thể giải mã response idempotency từ DB", e);
        }
    }

    private static String sha256Hex(String input) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static DefaultRedisScript<Long> createReleaseScript() {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setResultType(Long.class);
        script.setScriptText("""
                local val = redis.call('GET', KEYS[1])
                if not val then
                    return 0
                end
                local ok, obj = pcall(cjson.decode, val)
                if not ok then
                    return 0
                end
                if obj.status == 'PROCESSING' and obj.lockToken == ARGV[1] then
                    return redis.call('DEL', KEYS[1])
                end
                return 0
                """);
        return script;
    }
}

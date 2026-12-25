package com.fincore.transaction.otp;

import com.fincore.auth.service.UserQueryService;
import com.fincore.common.exception.AppException;
import com.fincore.common.exception.ErrorCode;
import com.fincore.transaction.dto.OtpChallengeResponse;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class OtpService {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String KEY_PREFIX = "otp:challenge:";

    private static final DefaultRedisScript<Long> CREATE_CHALLENGE_SCRIPT = createStoreScript();
    private static final DefaultRedisScript<String> VERIFY_AND_CONSUME_SCRIPT = createVerifyScript();

    private final StringRedisTemplate redisTemplate;
    private final OtpProperties otpProperties;
    private final UserQueryService userQueryService;
    private final OtpDeliveryChannel otpDeliveryChannel;

    public OtpChallengeResponse createChallenge(UUID userId, String toAccountNumber, BigDecimal normalizedAmount) {
        String challengeId = UUID.randomUUID().toString();
        String otpCode = String.format("%06d", RANDOM.nextInt(1_000_000));
        String codeHash = computeCodeHash(challengeId, otpCode);
        String ctxHash = computeCtxHash(userId, toAccountNumber, normalizedAmount, challengeId);

        String key = KEY_PREFIX + challengeId;
        redisTemplate.execute(
                CREATE_CHALLENGE_SCRIPT,
                List.of(key),
                userId.toString(),
                codeHash,
                ctxHash,
                String.valueOf(otpProperties.ttlSeconds()));

        String email = userQueryService.getEmail(userId);
        otpDeliveryChannel.sendOtp(email, challengeId, otpCode,
                otpProperties.ttlSeconds(), toAccountNumber, normalizedAmount);

        return new OtpChallengeResponse(challengeId, otpProperties.ttlSeconds());
    }

    public void verifyAndConsume(UUID userId, String challengeId, String otpCode,
                                 String toAccountNumber, BigDecimal normalizedAmount) {
        String key = KEY_PREFIX + challengeId;
        String expectedCodeHash = computeCodeHash(challengeId, otpCode);
        String expectedCtxHash = computeCtxHash(userId, toAccountNumber, normalizedAmount, challengeId);

        String result = redisTemplate.execute(
                VERIFY_AND_CONSUME_SCRIPT,
                List.of(key),
                userId.toString(),
                expectedCodeHash,
                expectedCtxHash,
                String.valueOf(otpProperties.maxAttempts()));

        if ("OK".equals(result)) {
            return;
        }
        if ("EXPIRED".equals(result) || result == null) {
            throw new AppException(ErrorCode.OTP_EXPIRED);
        }
        if ("LOCKED".equals(result)) {
            throw new AppException(ErrorCode.OTP_LOCKED);
        }
        if ("USED".equals(result)) {
            throw new AppException(ErrorCode.INVALID_OTP, "OTP đã được sử dụng, vui lòng yêu cầu OTP mới");
        }
        if ("CTX_MISMATCH".equals(result)) {
            throw new AppException(ErrorCode.INVALID_OTP, "OTP không khớp với thông tin giao dịch");
        }
        throw new AppException(ErrorCode.INVALID_OTP);
    }

    private String computeCodeHash(String challengeId, String otpCode) {
        return sha256Hex(otpProperties.secret() + ":" + challengeId + ":" + otpCode);
    }

    private String computeCtxHash(UUID userId, String toAccountNumber, BigDecimal normalizedAmount, String challengeId) {
        return sha256Hex(userId + ":" + toAccountNumber + ":" + normalizedAmount.toPlainString() + ":" + challengeId);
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

    private static DefaultRedisScript<Long> createStoreScript() {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setResultType(Long.class);
        script.setScriptText("""
                redis.call('HSET', KEYS[1],
                    'userId', ARGV[1],
                    'codeHash', ARGV[2],
                    'ctxHash', ARGV[3],
                    'attempts', '0',
                    'status', 'PENDING')
                redis.call('EXPIRE', KEYS[1], tonumber(ARGV[4]))
                return 1
                """);
        return script;
    }

    private static DefaultRedisScript<String> createVerifyScript() {
        DefaultRedisScript<String> script = new DefaultRedisScript<>();
        script.setResultType(String.class);
        script.setScriptText("""
                if redis.call('EXISTS', KEYS[1]) == 0 then
                    return 'EXPIRED'
                end
                local status = redis.call('HGET', KEYS[1], 'status')
                if status == 'LOCKED' then
                    return 'LOCKED'
                end
                if status == 'USED' then
                    return 'USED'
                end
                if status ~= 'PENDING' then
                    return 'EXPIRED'
                end
                local userId = redis.call('HGET', KEYS[1], 'userId')
                local ctxHash = redis.call('HGET', KEYS[1], 'ctxHash')
                if userId ~= ARGV[1] or ctxHash ~= ARGV[3] then
                    return 'CTX_MISMATCH'
                end
                local codeHash = redis.call('HGET', KEYS[1], 'codeHash')
                if codeHash ~= ARGV[2] then
                    local attempts = redis.call('HINCRBY', KEYS[1], 'attempts', 1)
                    if attempts >= tonumber(ARGV[4]) then
                        redis.call('HSET', KEYS[1], 'status', 'LOCKED')
                        return 'LOCKED'
                    end
                    return 'INVALID'
                end
                redis.call('HSET', KEYS[1], 'status', 'USED')
                return 'OK'
                """);
        return script;
    }
}

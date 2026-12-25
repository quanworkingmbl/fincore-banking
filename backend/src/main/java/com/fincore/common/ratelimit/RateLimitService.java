package com.fincore.common.ratelimit;

import com.fincore.common.exception.AppException;
import com.fincore.common.exception.ErrorCode;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class RateLimitService {

    private static final DefaultRedisScript<Long> INCR_WITH_EXPIRE_SCRIPT = createScript();

    private final StringRedisTemplate redisTemplate;
    private final RateLimitProperties rateLimitProperties;

    public void checkLimit(String operation, UUID userId) {
        String key = "rl:" + operation + ":" + userId;
        Long count = redisTemplate.execute(
                INCR_WITH_EXPIRE_SCRIPT,
                List.of(key),
                String.valueOf(rateLimitProperties.windowSeconds()));
        if (count != null && count > rateLimitProperties.maxRequests()) {
            throw new AppException(ErrorCode.RATE_LIMIT_EXCEEDED);
        }
    }

    private static DefaultRedisScript<Long> createScript() {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setResultType(Long.class);
        script.setScriptText("""
                local current = redis.call('INCR', KEYS[1])
                if current == 1 then
                    redis.call('EXPIRE', KEYS[1], tonumber(ARGV[1]))
                elseif redis.call('TTL', KEYS[1]) == -1 then
                    redis.call('EXPIRE', KEYS[1], tonumber(ARGV[1]))
                end
                return current
                """);
        return script;
    }
}

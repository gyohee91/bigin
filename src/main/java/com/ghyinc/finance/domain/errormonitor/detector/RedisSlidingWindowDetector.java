package com.ghyinc.finance.domain.errormonitor.detector;

import com.ghyinc.finance.domain.errormonitor.config.ErrorMonitorProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;

@Component
@RequiredArgsConstructor
public class RedisSlidingWindowDetector implements ErrorSpikeDetector {
    private final ErrorMonitorProperties properties;
    private final StringRedisTemplate redisTemplate;


    private static final String KEY_PREFIX = "ERR:";

    private static final RedisScript<List> DETECT_SCRIPT = RedisScript.of(
            """
            local cur = redis.call('INCR', KEYS[1])
            if cur == 1 then
              redis.call('EXPIRE', KEYS[1], tonumber(ARGV[1]) * 2)
            end
            local prev = tonumber(redis.call('GET', KEYS[2]) or '0')
            local est = math.floor(prev * (1 - tonumber(ARGV[4])) + cur)
            if est < tonumber(ARGV[2]) then
              return {0, est}
            end
            if redis.call('SET', KEYS[3], ARGV[5], 'NX', 'EX', tonumber(ARGV[3])) then
              return {1, est}
            end
            return {2, est}
            """, List.class);

    private static final RedisScript<Long> RELEASE_SCRIPT = RedisScript.of(
            """
            if redis.call('GET', KEYS[1]) == ARGV[1] then
              return redis.call('DEL', KEYS[1])
            end
            return 0
            """, Long.class);

    @Override
    public DetectionResult detect(String errorType, Instant occurredAt) {
        long bucket = 0L;

        List<?> result = redisTemplate.execute(
                DETECT_SCRIPT,
                List.of(bucketKey(errorType, bucket), bucketKey(errorType, bucket - 1), cooldownKey(errorType)),
                String.valueOf(properties.getWindowSeconds())
        );

        return new DetectionResult(DetectionResult.Decision.NORMAL, errorType, 0, 0, null, null);
    }

    @Override
    public void releaseCooldown(String errorType, String cooldownToken) {
        redisTemplate.execute(RELEASE_SCRIPT, List.of(cooldownKey(errorType), cooldownToken));
    }

    static String bucketKey(String errorType, long bucket) {
        return KEY_PREFIX + "{" + errorType + "}:" + bucket;
    }

    static String cooldownKey(String errorType) {
        return KEY_PREFIX + "{" + errorType + "}:cooldown";
    }
}

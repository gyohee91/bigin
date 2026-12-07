package com.ghyinc.finance.domain.errormonitor.detector;

import com.ghyinc.finance.domain.errormonitor.config.ErrorMonitorProperties;
import com.ghyinc.finance.domain.errormonitor.enums.DetectedBy;
import com.ghyinc.finance.domain.errormonitor.detector.DetectionResult.Decision;
import com.ghyinc.finance.domain.errormonitor.support.ErrorType;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Redis 기반 에러 급증 감지 (고정 버킷 2개의 가중 합산으로 슬라이딩 윈도우를 근사한다)
 *
 * <p>estimate = 직전 버킷 카운트 x (1 - 현재 버킷 경과 비율) + 현재 버킷 카운트
 * 버킷 경계에서 카운트가 리셋되어 급증을 놓치는 고정 윈도우의 단점을 줄인다.
 * 정확한 슬라이딩 윈도우(ZSET)보다 메모리의 연산이 작고, 값은 추정치다.</p>
 *
 * <p>카운트, 임계값 비교, 쿨다운 획득을 Lua 한번으로 처리해서 다중 Pod에서도 알림이 한 번만 발행된다.
 * 키에 {errorType} 해시태그를 써서 세 키가 항상 같은 슬롯에 놓인다.</p>
 *
 * <p>버킷은 Redis 시간이 아니라 이벤트 발생 시각(occurredAt) 기준이다. executor 큐 지연이 있어도
 * 발생 시점의 버킷에 집계되지만, Pod 간 시계 오차만큼 경계가 흔들릴 수 있다.</p>
 */
@Component
@RequiredArgsConstructor
public class RedisSlidingWindowDetector implements ErrorSpikeDetector {
    private final ErrorMonitorProperties properties;
    private final StringRedisTemplate redisTemplate;

    private static final String KEY_PREFIX = "ERR:";

    private static final int NORMAL = 0;
    private static final int FIRED = 1;
    private static final int SUPPRESSED = 2;

    /**
     * KEYS[1]=현재 버킷, KEYS[2]=직전 버킷, KEYS[3]=cooldown
     * ARGV[1]=windowSeconds, ARGV[2]=threshold, ARGV[3]=cooldownSeconds
     * ARGV[4]=현재 버킷 경과 비율(0~1), ARGV[5]=cooldown 토큰
     * 반환: {결과코드(0=NORMAL, 1=FIRED, 2=SUPPRESSED), 추정 건수}
     */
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
    public DetectedBy detectedBy() {
        return DetectedBy.REDIS;
    }

    @Override
    public DetectionResult detect(ErrorType errorType, Instant occurredAt) {
        long windowMills = properties.getWindowSeconds() * 1000L;
        long epochMills = occurredAt.toEpochMilli();
        long bucket = epochMills / windowMills;
        double elapseRatio = (epochMills % windowMills) / (double) windowMills;

        long threshold = properties.thresholdOf(errorType);
        String token = UUID.randomUUID().toString();

        List<?> result = redisTemplate.execute(
                DETECT_SCRIPT,
                List.of(bucketKey(errorType, bucket), bucketKey(errorType, bucket - 1), cooldownKey(errorType)),
                String.valueOf(properties.getWindowSeconds()),
                String.valueOf(threshold),
                String.valueOf(properties.getCooldownSeconds()),
                String.valueOf(elapseRatio),
                token
        );

        // 파이프라인/트랜잭션 컨텍스트이거나 비정상 응답 - 호출부(CB)가 Redis 실패로 보고 DB Fallback으로 넘어가게 한다
        if (result == null || result.size() < 2) {
            throw new IllegalStateException("Redis 감지 스크립트 응답이 비정상입니다. result=" + result);
        }

        int code = ((Number) result.get(0)).intValue();
        long estimated = ((Number) result.get(1)).longValue();

        return switch (code) {
            case NORMAL -> new DetectionResult(Decision.NORMAL, errorType, estimated, threshold, DetectedBy.REDIS, null);
            case FIRED -> new DetectionResult(Decision.FIRED, errorType, estimated, threshold, DetectedBy.REDIS, token);
            case SUPPRESSED -> new DetectionResult(Decision.SUPPRESSED, errorType, estimated, threshold, DetectedBy.REDIS, null);
            default -> throw new IllegalStateException("알 수 없는 감지 결과 코드: " + code);
        };
    }

    @Override
    public void releaseCooldown(ErrorType errorType, String cooldownToken) {
        // 토큰은 KEYS가 아니라 ARGV로 넘겨야 한다
        redisTemplate.execute(RELEASE_SCRIPT, List.of(cooldownKey(errorType)), cooldownToken);
    }

    static String bucketKey(ErrorType errorType, long bucket) {
        return KEY_PREFIX + "{" + errorType.value() + "}:" + bucket;
    }

    static String cooldownKey(ErrorType errorType) {
        return KEY_PREFIX + "{" + errorType.value() + "}:cooldown";
    }
}

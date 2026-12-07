package com.ghyinc.finance.domain.errormonitor.detector;

import com.ghyinc.finance.domain.errormonitor.enums.DetectedBy;
import com.ghyinc.finance.domain.errormonitor.metrics.ErrorMonitorMetrics;
import com.ghyinc.finance.domain.errormonitor.support.ErrorType;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;

@Slf4j
@Service
public class ErrorSpikeDetectionService {
    private final ErrorSpikeDetector redisDetector;
    private final ErrorSpikeDetector dbFallbackDetector;
    private final Map<DetectedBy, ErrorSpikeDetector> detectors = new EnumMap<>(DetectedBy.class);
    private final CircuitBreaker circuitBreaker;
    private final ErrorMonitorMetrics metrics;

    public static final String REDIS_CB_NAME = "errorMonitorRedis";

    public ErrorSpikeDetectionService(
            RedisSlidingWindowDetector redisDetector,
            DbFallbackDetector dbFallbackDetector,
            CircuitBreakerRegistry circuitBreakerRegistry,
            ErrorMonitorMetrics metrics
    ) {
        this.redisDetector = redisDetector;
        this.dbFallbackDetector = dbFallbackDetector;
        this.detectors.put(redisDetector.detectedBy(), redisDetector);
        this.detectors.put(dbFallbackDetector.detectedBy(), dbFallbackDetector);
        this.circuitBreaker = circuitBreakerRegistry.circuitBreaker(REDIS_CB_NAME);
        this.metrics = metrics;
    }

    /**
     * 평시에는 Redis, 서킷이 열렸거나 Redis가 실패하면 DB 폴백
     */
    public DetectionResult detect(ErrorType errorType, Instant occurredAt) {
        try {
            return circuitBreaker.executeSupplier(() -> redisDetector.detect(errorType, occurredAt));
        } catch (Exception e) {
            // CallNotPermittedException(OPEN) 또는 Redis 예외
            metrics.fallback();
            log.debug("[ErrorMonitor] Redis 감지 불가 → DB Fallback. errorType={}, cause={}", errorType, e.getClass().getSimpleName());
            return dbFallbackDetector.detect(errorType, occurredAt);
        }
    }

    /**
     * 쿨다운은 그 토큰을 만든 감지기에서만 풀 수 있다 (결과의 DetectedBy로 찾는다)
     */
    public void releaseCooldown(DetectionResult result) {
        if (result.cooldownToken() == null) return;
        ErrorSpikeDetector detector = detectors.get(result.detectedBy());
        if(detector == null) {
            log.warn("[ErrorMonitor] cooldown 해제할 감지기를 찾지 못했습니다. errorType={}, detectedBy={}",
                    result.errorType(), result.detectedBy());
            return;
        }
        try {
            detector.releaseCooldown(result.errorType(), result.cooldownToken());
        } catch (Exception e) {
            // 해제 실패 시 TTL(cooldownSeconds) 경과 후 자연 해제
            log.warn("[ErrorMonitor] cooldown 해제 실패. errorType={}", result.errorType(), e);
        }
    }
}

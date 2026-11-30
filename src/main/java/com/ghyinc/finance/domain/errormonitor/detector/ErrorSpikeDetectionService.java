package com.ghyinc.finance.domain.errormonitor.detector;

import com.ghyinc.finance.domain.errormonitor.enums.DetectedBy;
import com.ghyinc.finance.domain.errormonitor.metrics.ErrorMonitorMetrics;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Instant;

@Slf4j
@Service
public class ErrorSpikeDetectionService {
    private final RedisSlidingWindowDetector redisDetector;
    private final DbFallbackDetector dbFallbackDetector;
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
        this.circuitBreaker = circuitBreakerRegistry.circuitBreaker(REDIS_CB_NAME);
        this.metrics = metrics;
    }

    public DetectionResult detect(String errorType, Instant occurredAt) {
        try {
            return circuitBreaker.executeSupplier(() -> redisDetector.detect(errorType, occurredAt));
        } catch (Exception e) {
            // CallNotPermittedException(OPEN) 또는 Redis 예외
            metrics.fallback();
            log.debug("[ErrorMonitor] Redis 감지 불가 → DB Fallback. errorType={}, cause={}", errorType, e.getClass().getSimpleName());
            return dbFallbackDetector.detect(errorType, occurredAt);
        }
    }

    public void releaseCooldown(DetectionResult result) {
        if (result.cooldownToken() == null)
            return;
        try {
            if (result.detectedBy() == DetectedBy.REDIS) {
                redisDetector.releaseCooldown(result.errorType(), result.cooldownToken());
            } else {
                dbFallbackDetector.releaseCooldown(result.errorType(), result.cooldownToken());
            }
        } catch (Exception e) {
            // 해제 실패 시 TTL(cooldownSeconds) 경과 후 자연 해제
            log.warn("[ErrorMonitor] cooldown 해제 실패. errorType={}", result.cooldownToken(), e);
        }
    }
}

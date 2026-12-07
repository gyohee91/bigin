package com.ghyinc.finance.domain.errormonitor.detector;

import com.ghyinc.finance.domain.errormonitor.enums.DetectedBy;
import com.ghyinc.finance.domain.errormonitor.metrics.ErrorMonitorMetrics;
import com.ghyinc.finance.domain.errormonitor.detector.DetectionResult.Decision;
import com.ghyinc.finance.domain.errormonitor.support.ErrorType;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ErrorSpikeDetectionServiceTest {
    static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");
    static final ErrorType TYPE = ErrorType.of("CB_OPEN:KAKAO");

    @Mock RedisSlidingWindowDetector redisDetector;
    @Mock DbFallbackDetector dbFallbackDetector;
    @Mock ErrorMonitorMetrics metrics;

    ErrorSpikeDetectionService service;

    @BeforeEach
    void setUp() {
        when(redisDetector.detectedBy()).thenReturn(DetectedBy.REDIS);
        when(dbFallbackDetector.detectedBy()).thenReturn(DetectedBy.DB_FALLBACK);
        service = new ErrorSpikeDetectionService(
                redisDetector, dbFallbackDetector, CircuitBreakerRegistry.ofDefaults(), metrics);
    }

    private static DetectionResult result(DetectedBy by, String token) {
        return new DetectionResult(Decision.FIRED, TYPE, 3, 1, by, token);
    }

    @Test
    @DisplayName("Redis 가 정상이면 Redis 결과를 쓰고 폴백하지 않는다")
    void redisHealthy_usesRedis() {
        DetectionResult redisResult = result(DetectedBy.REDIS, "tok");
        when(redisDetector.detect(TYPE, NOW)).thenReturn(redisResult);

        assertThat(service.detect(TYPE, NOW)).isSameAs(redisResult);

        verify(dbFallbackDetector, never()).detect(any(), any());
        verify(metrics, never()).fallback();
    }

    @Test
    @DisplayName("Redis 가 예외를 던지면 DB 폴백 결과를 쓰고 fallback 메트릭을 올린다")
    void redisFails_fallsBack() {
        DetectionResult dbResult = result(DetectedBy.DB_FALLBACK, "tok-db");
        when(redisDetector.detect(TYPE, NOW)).thenThrow(new IllegalStateException("redis down"));
        when(dbFallbackDetector.detect(TYPE, NOW)).thenReturn(dbResult);

        assertThat(service.detect(TYPE, NOW)).isSameAs(dbResult);

        verify(metrics).fallback();
    }

    @Test
    @DisplayName("쿨다운 해제는 결과를 만든 감지기에게만 요청한다 (REDIS)")
    void release_routesToRedis() {
        service.releaseCooldown(result(DetectedBy.REDIS, "tok"));

        verify(redisDetector).releaseCooldown(TYPE, "tok");
        verify(dbFallbackDetector, never()).releaseCooldown(any(), any());
    }

    @Test
    @DisplayName("쿨다운 해제는 결과를 만든 감지기에게만 요청한다 (DB_FALLBACK)")
    void release_routesToDbFallback() {
        service.releaseCooldown(result(DetectedBy.DB_FALLBACK, "tok-db"));

        verify(dbFallbackDetector).releaseCooldown(TYPE, "tok-db");
        verify(redisDetector, never()).releaseCooldown(any(), any());
    }

    @Test
    @DisplayName("쿨다운 토큰이 없으면(NORMAL/SUPPRESSED) 아무것도 호출하지 않는다")
    void release_withoutToken_isNoop() {
        service.releaseCooldown(result(DetectedBy.REDIS, null));

        verify(redisDetector, never()).releaseCooldown(any(), any());
        verify(dbFallbackDetector, never()).releaseCooldown(any(), any());
    }

    @Test
    @DisplayName("해제 중 예외는 삼킨다 (TTL 로 자연 해제된다)")
    void release_failureIsSwallowed() {
        doThrow(new IllegalStateException("redis down")).when(redisDetector).releaseCooldown(any(), any());

        assertThatCode(() -> service.releaseCooldown(result(DetectedBy.REDIS, "tok")))
                .doesNotThrowAnyException();
    }
}
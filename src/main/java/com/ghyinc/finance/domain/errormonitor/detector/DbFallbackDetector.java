package com.ghyinc.finance.domain.errormonitor.detector;

import com.ghyinc.finance.domain.errormonitor.config.ErrorMonitorProperties;
import com.ghyinc.finance.domain.errormonitor.enums.DetectedBy;
import com.ghyinc.finance.domain.errormonitor.repository.ErrorEventRepository;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.UUID;

/**
 * Redis 장애 시 fallback 감지
 *
 * <p>이미지 설계처럼 이벤트마다 DB COUNT를 날리면 , 에러 급증 = DB 집계 쿼리 급증이 되어
 * (특히 DB가 원인인 장애라면) 장애를 증폭시킨다. 그래서 errorType별 COUNT 결과를 Caffeine에
 * fallbackQueryIntervalSeconds 동안 캐시한다. Caffeine.get(key, loader)는 같은 key에 대해
 * 로더를 1회만 실행하므로 인스턴스당 errorType별 N초에 쿼리 1회로 상한이 생긴다.</p>
 *
 * <p>한계(의도된 트레이오프): cooldown이 인스턴스 로컬이라 Redis 장애 중에는 인스턴스 수만큼 중복 알림이
 * 나갈 수 있고, 캐시 주기만큼 감지가 늦다. 정확도보다 "장애 중에도 최소한 알림은 나간다"를 우선한다.</p>
 */
@Slf4j
@Component
public class DbFallbackDetector implements ErrorSpikeDetector {
    private final ErrorEventRepository errorEventRepository;
    private final ErrorMonitorProperties properties;
    private final Cache<String, Long> countCache;
    private final Cache<String, String> cooldownCache;

    public DbFallbackDetector(
            ErrorEventRepository errorEventRepository,
            ErrorMonitorProperties properties
    ) {
        this.errorEventRepository = errorEventRepository;
        this.properties = properties;
        this.countCache = Caffeine.newBuilder()
                .expireAfterWrite(Duration.ofSeconds(properties.getFallbackQueryIntervalSeconds()))
                .maximumSize(10_000)
                .build();
        this.cooldownCache = Caffeine.newBuilder()
                .expireAfterWrite(Duration.ofSeconds(properties.getCooldownSeconds()))
                .maximumSize(10_000)
                .build();
    }

    @Override
    public DetectionResult detect(String errorType, Instant occurredAt) {
        long threshold = properties.thresholdOf(errorType);
        long count = countCache.get(errorType, type -> this.queryCount(type, occurredAt));

        if (count < threshold) {
            return new DetectionResult(DetectionResult.Decision.NORMAL, errorType, count, threshold,
                    DetectedBy.DB_FALLBACK, null);
        }

        String token = UUID.randomUUID().toString();
        boolean acquired = cooldownCache.asMap().putIfAbsent(errorType, token) == null;
        return new DetectionResult(
                acquired ? DetectionResult.Decision.FIRED : DetectionResult.Decision.SUPPRESSED,
                errorType, count, threshold, DetectedBy.DB_FALLBACK, null
        );
    }

    @Override
    public void releaseCooldown(String errorType, String cooldownToken) {
        cooldownCache.asMap().remove(errorType, cooldownToken);
    }

    private long queryCount(String errorType, Instant occurredAt) {
        try {
            LocalDateTime from = LocalDateTime.ofInstant(
                    occurredAt.minusSeconds(properties.getWindowSeconds()), ZoneId.systemDefault());
            return errorEventRepository.countByErrorTypeAndOccurredAtGreaterThanEqual(errorType, from);
        } catch (Exception e) {
            // DB까지 죽은 상황 - 감지 불가. 0으로 캐시해 주기 동안 재조회도 막는다.
            log.error("[ErrorMonitor] DB fallback 집계 실패. errorType={}", errorType, e);
            return 0L;
        }
    }
}

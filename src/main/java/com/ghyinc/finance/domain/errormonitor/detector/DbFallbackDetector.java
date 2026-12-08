package com.ghyinc.finance.domain.errormonitor.detector;

import com.ghyinc.finance.domain.errormonitor.config.ErrorMonitorProperties;
import com.ghyinc.finance.domain.errormonitor.enums.DetectedBy;
import com.ghyinc.finance.domain.errormonitor.repository.ErrorEventRepository;
import com.ghyinc.finance.domain.errormonitor.detector.DetectionResult.Decision;
import com.ghyinc.finance.domain.errormonitor.support.ErrorMonitorTime;
import com.ghyinc.finance.domain.errormonitor.support.ErrorType;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Redis 장애 시 fallback 감지
 *
 * <p>이벤트마다 DB COUNT를 날리면 에러 급증 = DB 집계 쿼리 급증이 되어(특히 DB가 원인인 장애라면)
 * 장애를 증폭시킨다. 그래서 errorType별 COUNT를 fallbackQueryIntervalSeconds 동안 스냅샷으로 캐시한다.
 * Caffeine.get(key, loader)는 같은 key에 대해 로더를 1회만 실행하므로 인스턴스당 errorType별 N초에
 * 쿼리 1회로 상한이 생긴다.</p>
 *
 * <p>추정 건수 = 스냅샷 시점의 DB 건수 + 스냅샷 이후 이 인스턴스가 관측한 건수.
 * 감지는 이력 저장보다 먼저 수행되므로 DB COUNT에는 현재 이벤트가 없다. 관측 카운터를 더해
 * 현재 이벤트를 포함시키고(임계값 1인 타입도 첫 건에 감지), 캐시 주기 동안의 급증도 반영한다.</p>
 *
 * <p>DB 조회가 실패하면 DB 건수는 0으로 두고 관측 카운터만으로 판단한다. (최대 캐시 주기분의 추정)
 * 같은 주기 동안 재조회하지 않으므로 죽은 DB를 두드리지 않는다.</p>
 *
 * <p>한계(의도된 트레이오프): cooldown이 인스턴스 로컬이라 Redis 장애 중에는 인스턴스 수만큼 중복 알림이
 * 나갈 수 있고, 다른 인스턴스가 받은 이벤트는 다음 스냅샷에서야 반영된다. 정확도보다
 * "장애 중에도 최소한 알림은 나간다"를 우선한다.</p>
 */
@Slf4j
@Component
public class DbFallbackDetector implements ErrorSpikeDetector {
    private final ErrorEventRepository errorEventRepository;
    private final ErrorMonitorProperties properties;
    private final Cache<ErrorType, SnapShot> snapShotCache;
    private final Cache<ErrorType, String> cooldownCache;

    /**
     * DB 집계 시점 건수와, 그 이후 이 인스턴스가 감지 요청으로 관측한 건수(observed)
     */
    private record SnapShot(long dbCount, AtomicLong observed) {
        static SnapShot of(long dbCount) {
            return new SnapShot(dbCount, new AtomicLong());
        }
    }

    public DbFallbackDetector(
            ErrorEventRepository errorEventRepository,
            ErrorMonitorProperties properties
    ) {
        this.errorEventRepository = errorEventRepository;
        this.properties = properties;
        this.snapShotCache = Caffeine.newBuilder()
                .expireAfterWrite(Duration.ofSeconds(properties.getFallbackQueryIntervalSeconds()))
                .maximumSize(10_000)
                .build();
        this.cooldownCache = Caffeine.newBuilder()
                .expireAfterWrite(Duration.ofSeconds(properties.getCooldownSeconds()))
                .maximumSize(10_000)
                .build();
    }

    @Override
    public DetectedBy detectedBy() {
        return DetectedBy.DB_FALLBACK;
    }

    @Override
    public DetectionResult detect(ErrorType errorType, Instant occurredAt) {
        long threshold = properties.thresholdOf(errorType);
        SnapShot snapShot = snapShotCache.get(errorType, type -> this.takeSnapShot(errorType, occurredAt));
        long estimated = snapShot.dbCount() + snapShot.observed().incrementAndGet();

        if (estimated < threshold) {
            return new DetectionResult(Decision.NORMAL, errorType, estimated, threshold,
                    DetectedBy.DB_FALLBACK, null);
        }

        String token = UUID.randomUUID().toString();
        if (cooldownCache.asMap().putIfAbsent(errorType, token) == null) {
            return new DetectionResult(
                    Decision.FIRED, errorType, estimated, threshold,
                    DetectedBy.DB_FALLBACK, token
            );
        }
        return new DetectionResult(
                Decision.SUPPRESSED, errorType, estimated, threshold,
                DetectedBy.DB_FALLBACK, null
        );
    }

    @Override
    public void releaseCooldown(ErrorType errorType, String cooldownToken) {
        cooldownCache.asMap().remove(errorType, cooldownToken);
    }

    private SnapShot takeSnapShot(ErrorType errorType, Instant occurredAt) {
        try {
            LocalDateTime from = ErrorMonitorTime.toLocal(occurredAt.minusSeconds(properties.getWindowSeconds()));
            return SnapShot.of(errorEventRepository.countByErrorTypeAndOccurredAtGreaterThanEqual(errorType.value(), from));
        } catch (Exception e) {
            // DB까지 죽은 상황 - 이번 주기 동안은 관측 카운터만으로 판단하고, 주기가 끝날 때까지 재조회하지 않는다.
            log.error("[ErrorMonitor] DB fallback 집계 실패. errorType={}", errorType, e);
            return SnapShot.of(0L);
        }
    }
}

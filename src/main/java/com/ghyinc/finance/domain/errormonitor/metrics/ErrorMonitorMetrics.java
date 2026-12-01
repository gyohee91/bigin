package com.ghyinc.finance.domain.errormonitor.metrics;

import com.ghyinc.finance.domain.errormonitor.enums.ErrorCategory;
import com.ghyinc.finance.domain.errormonitor.enums.ErrorSource;
import com.ghyinc.finance.global.metrics.EnumCounters;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 이미지의 "측정 항목"을 Prometheus로 노출한다.
 * - 감지 지연      : error_monitor_detection_latency_seconds (p50/p95/p99)
 * - 중복 알림 억제  : error_monitor_alerts_total{result="suppressed"}
 * - fallback 진입 : error_monitor_fallback_total
 * - 수집 유실      : error_monitor_events_dropped_total
 */
@Component
public class ErrorMonitorMetrics {
    private final EnumCounters<ErrorSource> received;
    private final EnumCounters<ErrorCategory> suppressed;
    private final EnumCounters<ErrorCategory> sent;
    private final EnumCounters<ErrorCategory> failed;
    private final EnumCounters<ErrorCategory> grouped;
    private final Counter dropped;
    private final Counter fallback;
    private final Timer detectionLatency;

    private static final String ALERTS = "error_monitor.alerts";
    private static final String ALERTS_DESC = "에러 알림 처리 결과(억제/발송/실패)";

    public ErrorMonitorMetrics(MeterRegistry meterRegistry) {
        this.received = new EnumCounters<>(ErrorSource.class, meterRegistry,
                "error_monitor.events.received", "source", Tags.empty(), "수집된 에러 이벤트 수");
        this.suppressed = new EnumCounters<>(ErrorCategory.class, meterRegistry,
                ALERTS, "category", Tags.of("result", "suppressed"), ALERTS_DESC);
        this.sent = new EnumCounters<>(ErrorCategory.class, meterRegistry,
                ALERTS, "category", Tags.of("result", "sent"), ALERTS_DESC);
        this.failed = new EnumCounters<>(ErrorCategory.class, meterRegistry,
                ALERTS, "category", Tags.of("result", "failed"), ALERTS_DESC);
        this.grouped = new EnumCounters<>(ErrorCategory.class, meterRegistry,
                ALERTS, "category", Tags.of("result", "grouped"), ALERTS_DESC);

        this.dropped = Counter.builder("error_monitor.events.dropped")
                .description("errorEventExecutor 포화로 유실된 에러 이벤트 수").register(meterRegistry);
        this.fallback = Counter.builder("error_monitor.events.fallback")
                .description("Redis 감지 불가로 DB Fallback 진입 횟수").register(meterRegistry);
        this.detectionLatency = Timer.builder("error_monitor.detection.latency")
                .description("임계값 초과로 이벤트 발생 → 알림 발송 완료까지")
                .publishPercentiles(0.5, 0.95, 0.99)
                .register(meterRegistry);
    }

    public void received(ErrorSource source) {
        received.increment(source);
    }

    public void suppressed(String category) {
        suppressed.increment(ErrorCategory.of(category));
    }

    public void alertSent(String category, Duration latency) {
        sent.increment(ErrorCategory.of(category));
        detectionLatency.record(latency);
    }

    public void alertFailed(String category) {
        failed.increment(ErrorCategory.of(category));
    }

    public void dropped() {
        dropped.increment();
    }

    public void fallback() {
        fallback.increment();
    }

    /**
     * 윈도우 동안 개별 발송 대신 요약으로 묶인 알림 수
     */
    public void grouped(String category) {
        grouped.increment(ErrorCategory.of(category));
    }
}

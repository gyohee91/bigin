package com.ghyinc.finance.domain.errormonitor.metrics;

import com.ghyinc.finance.domain.errormonitor.enums.ErrorCategory;
import com.ghyinc.finance.domain.errormonitor.enums.ErrorSource;
import com.ghyinc.finance.global.metrics.EnumCounters;
import io.micrometer.core.instrument.*;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Queue;

/**
 * 에러 모니터링 메트릭 (Prometheus 이름은 점이 밑줄로 바뀐다).
 * - 감지 지연      : error_monitor_detection_latency_seconds (p50/p95/p99)
 * - 알림 처리 결과  : error_monitor_alerts{result=suppressed|sent|failed|grouped, category}
 * - fallback 진입 : error_monitor_fallback_total
 * - 수집 유실      : error_monitor_events_dropped_total
 * - 감지 불능      : error_monitor.detection.failed{category} (Redis/DB 모두 실패 = 알림이 못 나가는 상태)
 */
@Component
public class ErrorMonitorMetrics {
    private final EnumCounters<ErrorSource> received;
    private final EnumCounters<ErrorCategory> suppressed;
    private final EnumCounters<ErrorCategory> sent;
    private final EnumCounters<ErrorCategory> failed;
    private final EnumCounters<ErrorCategory> grouped;
    private final EnumCounters<ErrorCategory> detectionFailed;
    private final Counter dropped;
    private final Counter fallback;
    private final Timer detectionLatency;
    private final MeterRegistry meterRegistry;
    private final Counter persistDropped;
    private final Counter persistFailed;
    private final Counter persistSampledOut;

    private static final String ALERTS = "error_monitor.alerts";
    private static final String ALERTS_DESC = "에러 알림 처리 결과(억제/발송/실패)";

    public ErrorMonitorMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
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
        this.detectionFailed = new EnumCounters<>(ErrorCategory.class, meterRegistry,
                "error_monitor.detection.failed", "category", Tags.empty(),
                "Redis/DB Fallback 모두 실패해 감지하지 못한 에러 이벤트 수 (알림이 나갈 수 없는 상태)");

        this.dropped = Counter.builder("error_monitor.events.dropped")
                .description("errorEventExecutor 포화로 유실된 에러 이벤트 수").register(meterRegistry);
        this.fallback = Counter.builder("error_monitor.events.fallback")
                .description("Redis 감지 불가로 DB Fallback 진입 횟수").register(meterRegistry);
        this.detectionLatency = Timer.builder("error_monitor.detection.latency")
                .description("임계값 초과로 이벤트 발생 → 알림 발송 완료까지")
                .publishPercentiles(0.5, 0.95, 0.99)
                .register(meterRegistry);
        this.persistDropped = Counter.builder("error_monitor.persist.dropped")
                .description("저장 큐 포화로 유실된 에러 이력 수")
                .register(meterRegistry);
        this.persistFailed = Counter.builder("error_monitor.persist.failed")
                .description("배치 저장 실패로 유실된 에러 이력 수")
                .register(meterRegistry);
        this.persistSampledOut = Counter.builder("error_monitor.persist.sampled_out")
                .description("샘플링 상한 초과로 저장하지 않은 에러 이력 수")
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
     * Redis와 DB Fallback 이 모두 실패해서 감지 자체를 못 한 이벤트 수
     * 이 값이 증가하는 동안에는 임계값을 넘어도 알림이 나가지 않는다.
     */
    public void detectionFailed(String category) {
        detectionFailed.increment(ErrorCategory.of(category));
    }

    /**
     * 윈도우 동안 개별 발송 대신 요약으로 묶인 알림 수
     */
    public void grouped(String category) {
        grouped.increment(ErrorCategory.of(category));
    }

    public void persistDropped() {
        persistDropped.increment();
    }

    public void persistFailed(int count) {
        persistFailed.increment(count);
    }

    public void persistSampledOut() {
        persistSampledOut.increment();
    }

    /**
     * 보존 기간 만료로 삭제한 행 수. table = event | alert_history
     */
    public void retentionDeleted(String table, int count) {
        meterRegistry.counter("error_monitor.retention.deleted", "table", table).increment(count);
    }

    /**
     * 저장 대기 큐 깊이 게이지. 큐를 강하게 참조하는 쪽(ErrorEventWriter)이 수명을 가진다.
     */
    public void bindPersistQueue(Queue<?> queue) {
        Gauge.builder("error_monitor.persist.queue.size", queue, Queue::size)
                .description("저장 대기 중인 에러 이력 수")
                .register(meterRegistry);
    }
}

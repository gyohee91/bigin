package com.ghyinc.finance.domain.errormonitor.service;

import com.ghyinc.finance.domain.errormonitor.config.ErrorMonitorProperties;
import com.ghyinc.finance.domain.errormonitor.entity.ErrorEvent;
import com.ghyinc.finance.domain.errormonitor.metrics.ErrorMonitorMetrics;
import com.ghyinc.finance.domain.errormonitor.repository.ErrorEventRepository;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;

@Slf4j
@Component
public class ErrorEventWriter {
    private final ErrorEventRepository errorEventRepository;
    private final ErrorMonitorProperties properties;
    private final ErrorMonitorMetrics metrics;
    private final BlockingQueue<ErrorEvent> queue;
    private ScheduledExecutorService scheduler;
    private volatile long lastFailureLoggedAt;

    /** 한 번의 틱에서 연속으로 처리할 최대 배치 수. 큐가 계속 차있어도 스레드가 한 틱에 매이지 않게 한다 */
    private static final int MAX_BATCHES_PER_TICK = 10;
    private static final int FAILURE_LOG_INTERVAL_MS = 10_000;

    public ErrorEventWriter(
            ErrorEventRepository errorEventRepository,
            ErrorMonitorProperties properties,
            ErrorMonitorMetrics metrics) {
        this.errorEventRepository = errorEventRepository;
        this.properties = properties;
        this.metrics = metrics;
        this.queue = new LinkedBlockingQueue<>(Math.max(1, properties.getPersist().getQueueCapacity()));
        metrics.bindPersistQueue(queue);
    }

    @PostConstruct
    void start() {
        long interval = Math.max(10, properties.getPersist().getFlushIntervalMs());
        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "error-event-writer");
            thread.setDaemon(true);
            return thread;
        });
        scheduler.scheduleWithFixedDelay(this::flushSafety, interval, interval, TimeUnit.MILLISECONDS);
    }

    @PreDestroy
    void stop() {
        if (scheduler != null) {
            scheduler.shutdown();
        }
        this.flushSafety();     // 종료 시점에 남은 이력을 한 번 더 비운다 (DB가 죽어 있으면 버려진다)
    }

    /**
     * 논블로킹. 큐가 가득 차면 이 이벤트의 이력만 버린다.
     */
    public void enqueue(ErrorEvent errorEvent) {
        if (!queue.offer(errorEvent)) {
            metrics.persistDropped();
        }
    }

    void flush() {
        int batchSize = Math.max(1, properties.getPersist().getBatchSize());
        for (int i = 0; i < MAX_BATCHES_PER_TICK; i++) {
            List<ErrorEvent> batch = new ArrayList<>(batchSize);
            queue.drainTo(batch, batchSize);
            if (batch.isEmpty()) {
                return;
            }
            try {
                errorEventRepository.saveAll(batch);
            } catch (Exception e) {
                // DB 장애 - 이 배치는 이번 틱을 끝낸다. 남은 이벤트는 다음 틱에 시도한다
                metrics.persistFailed(batch.size());
                this.logFailure(batch.size(), e);
                return;
            }
            if (batch.size() < batchSize) {
                return;
            }
        }
    }

    private void flushSafety() {
        try {
            this.flush();
        } catch (Throwable t) {
            // 의도적으로 Throwable: 스케줄 작업에서 예외/Error 가 새면 이후 틱이 모두 중단되어 이력 저장이 영구히 멈춘다.
            log.error("[ErrorMonitor] 이력 저장 틱 실패", t);  // 스케줄러 스레드가 죽지 않게 한다
        }
    }

    /**
     * 장애 중에 틱마다 스택트레이스가 쏟아지지 않도록 10초에 한 번만 남긴다.
     */
    private void logFailure(int lostCount, Exception e) {
        long now = System.currentTimeMillis();
        if (now - lastFailureLoggedAt >= FAILURE_LOG_INTERVAL_MS) {
            lastFailureLoggedAt = now;
            log.error("[ErrorMonitor] 에러 이력 배치 저장 실패. 유실 {}건, 큐 대기 {}건", lostCount, queue.size(), e);
        }
    }
}

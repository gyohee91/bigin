package com.ghyinc.finance.domain.errormonitor.alert;

import com.ghyinc.finance.domain.errormonitor.config.ErrorMonitorProperties;
import com.ghyinc.finance.domain.errormonitor.detector.DetectionResult;
import com.ghyinc.finance.domain.errormonitor.detector.ErrorSpikeDetectionService;
import com.ghyinc.finance.domain.errormonitor.metrics.ErrorMonitorMetrics;
import com.ghyinc.finance.domain.errormonitor.support.ErrorTypes;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;

/**
 * 알림 발송 진입점. 두 가지를 막는다.
 *
 * <p>1)카테고리 단위 묶기(leading + trailing): 카테고리에서 처음 FIRED가 나오면 즉시 발송하고 윈도우를 연다.
 * 윈도우 동안의 FIRED는 버퍼에 쌓았다가 윈도우가 끝날 때 요약 1건(1건뿐이면 개별)으로 보낸다.
 * 요약을 보냈으면 윈도우를 한 번 더 열어, 폭풍이 이어지는 동안 카테고리당 윈도우마다 최대 1건으로 상한을 건다.
 * 쿨다운은 여전히 errorType 단위다 - 묶기는 "발송"만 합칠 뿐 감지에는 영향이 없다.</p>
 *
 * <p>2)비동기 발송 + 실패 처리: alertExecutor로 넘기고 즉시 돌아온다. 제출 거절/최종 실패 시
 * 알림에 포함된 모든 errorType의 쿨다운을 해제해 다음 이벤트가 재시도하게 한다.</p>
 *
 * <p>한계: 윈도우 상태는 인스턴스 별이다. 종료 시점에 버퍼에 남은 알림은 유실될 수 있다.</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AlertDispatcher {
    private final ErrorAlertService alertService;
    private final ErrorSpikeDetectionService detectionService;
    private final ErrorMonitorMetrics metrics;
    private final ErrorMonitorProperties properties;
    private final Executor alertExecutor;
    private final ScheduledExecutorService scheduler;
    private final Map<String, Group> groups = new ConcurrentHashMap<>();

    private static final class Group {
        boolean open;
        final List<SingleAlert> pending = new ArrayList<>();
        // 상한 초과분은 알림 목록에는 넣지 않지만, 발송 실패 시 쿨다운을 풀어야 하므로 감지 결과는 들고 있는다.
        final List<DetectionResult> omitted = new ArrayList<>();
    }

    @Autowired
    public AlertDispatcher(
            ErrorAlertService alertService,
            ErrorSpikeDetectionService detectionService,
            ErrorMonitorMetrics metrics,
            ErrorMonitorProperties properties,
            @Qualifier("alertExecutor") Executor alertExecutor) {
        this(alertService, detectionService, metrics, properties, alertExecutor, newScheduler());
    }

    private static ScheduledExecutorService newScheduler() {
        return Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "error-alert-group");
            thread.setDaemon(true);
            return thread;
        });
    }

    @PreDestroy
    void shutdown() {
        long pending = groups.values().stream()
                .mapToLong(group -> {
                    synchronized (group) {
                        return group.pending.size() + group.omitted.size();
                    }
                }).sum();
        if (pending > 0) {
            log.warn("[ErrorMonitor] 종료 시점에 묶음 대기 중이던 알림 {}건이 발송되지 못했습니다.", pending);
        }
        scheduler.shutdownNow();
    }

    public void dispatch(SingleAlert message) {
        int windowSeconds = properties.getAlert().getGroupWindowSeconds();
        if (windowSeconds <= 0) {
            this.submit(message);
            return;
        }

        String category = ErrorTypes.categoryOf(message.errorType());
        Group group = groups.computeIfAbsent(category, k -> new Group());

        synchronized (group) {
            if (group.open) {
                if (group.pending.size() < Math.max(1, properties.getAlert().getGroupMaxMembers())) {
                    group.pending.add(message);
                } else {
                    group.omitted.add(message.detection());
                }
                metrics.grouped(category);
                return;
            }
            // 윈도우가 닫혀 있다 = 이 카테고리의 첫 알림: 즉시 발송하고 윈도우를 연다
            group.open = this.scheduleFlush(category, group);
        }
        this.submit(message);
    }

    private boolean scheduleFlush(String category, Group group) {
        try {
            scheduler.schedule(() -> this.flush(category, group),
                    properties.getAlert().getGroupWindowSeconds(), TimeUnit.SECONDS);
            return true;
        } catch (RejectedExecutionException e) {
            // 스케줄러 종료 중 - 묶지 않고 개별 발송으로 둔다.
            return false;
        }
    }

    private void flush(String category, Group group) {
        AlertMessage toSend = null;
        try {
            synchronized (group) {
                if (group.pending.isEmpty()) {
                    group.open = false;     // 윈도우 동안 아무 것도 안 쌓였다 - 다음 FIRED는 다시 즉시 발송
                    return;
                }
                List<SingleAlert> batch = List.copyOf(group.pending);
                List<DetectionResult> omitted = List.copyOf(group.omitted);
                group.pending.clear();
                group.omitted.clear();
                toSend = (batch.size() == 1 && omitted.isEmpty()) ? batch.get(0) : AlertMessage.group(batch, omitted);
                // 요약을 보냈으므로 윈도우를 한번 더 유지한다 (카테고리당 윈도우마다 1건 상한)
                group.open = this.scheduleFlush(category, group);
            }
        } catch (Exception | Error t) {
            synchronized (group) {
                log.error("[ErrorMonitor] 알림 묶음 flush 실패. category={}", category, t);
                group.open = false;
            }
            if (t instanceof Error error)   throw error;
        }
        if (toSend != null) {
            this.submit(toSend);
        }
    }

    private void submit(AlertMessage message) {
        try {
            alertExecutor.execute(() -> {
                try {
                    alertService.send(message);     // @Retryable/@Recover는 프록시를 통해 이 스레드 안에서 동작
                } catch (Exception | Error t) {
                    // @Recover가 처리하지 못한 예외 - 쿨다운을 풀어 다음 이벤트가 재시도할 수 있게 한다.
                    log.error("[ErrorMonitor] 알림 발송 중 예외. errorType={}", message.errorType(), t);
                    this.onAlertFailed(message);
                    if (t instanceof Error error) {
                        throw error;
                    }
                }
            });
        } catch (RejectedExecutionException e) {
            // alertExecutor 포화(Dooray 장애 등) - 발송 못 했으므로 cooldown 해제
            log.error("[ErrorMonitor] 알림 제출 실패(alertExecutor 포화). errorType={}", message.errorType(), e);
            this.onAlertFailed(message);
        }
    }

    private void onAlertFailed(AlertMessage message) {
        message.releasableDetections().forEach(detectionService::releaseCooldown);
        metrics.alertFailed(ErrorTypes.categoryOf(message.errorType()));
    }
}

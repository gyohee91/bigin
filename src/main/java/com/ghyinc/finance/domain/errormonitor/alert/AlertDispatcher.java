package com.ghyinc.finance.domain.errormonitor.alert;

import com.ghyinc.finance.domain.errormonitor.config.ErrorMonitorProperties;
import com.ghyinc.finance.domain.errormonitor.metrics.ErrorMonitorMetrics;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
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
public class AlertDispatcher {
    private final AlertGrouper grouper;
    private final AlertSubmitter alertSubmitter;
    private final ErrorMonitorMetrics metrics;
    private final ErrorMonitorProperties properties;
    private final ScheduledExecutorService scheduler;

    @Autowired
    public AlertDispatcher(
            AlertGrouper grouper,
            AlertSubmitter alertSubmitter,
            ErrorMonitorMetrics metrics,
            ErrorMonitorProperties properties) {
        this(grouper, alertSubmitter, metrics, properties, newScheduler());
    }

    AlertDispatcher(
            AlertGrouper grouper,
            AlertSubmitter alertSubmitter,
            ErrorMonitorMetrics metrics,
            ErrorMonitorProperties properties,
            ScheduledExecutorService scheduler) {
        this.grouper = grouper;
        this.alertSubmitter = alertSubmitter;
        this.metrics = metrics;
        this.properties = properties;
        this.scheduler = scheduler;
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
        scheduler.shutdownNow();    // 예약된 flush는 아래에서 직접 비우므로 더 필요하지 않다

        List<AlertMessage> remaining = grouper.drainAll();
        if (remaining.isEmpty()) {
            return;
        }
        log.info("[ErrorMonitor] 종료 전에 묶음 대기 중이던 알림 {}건을 발송합니다.", remaining.size());
        for (AlertMessage message : remaining) {
            try {
                alertSubmitter.submit(message);
            } catch (Exception e) {
                // 종료 절차를 막지 않는다. 제출 실패 보상은 submitter가 처리한다
                log.warn("[ErrorMonitor] 종료 전 알림 제출 실패. errorType={}", message.errorType(), e);
            }
        }
    }

    public void dispatch(SingleAlert message) {
        int windowSeconds = properties.getAlert().getGroupWindowSeconds();
        if (windowSeconds <= 0) {
            alertSubmitter.submit(message);
            return;
        }

        String category = message.category();
        Optional<SingleAlert> sendNow = grouper.offer(message, () -> this.scheduleFlush(category));
        if (sendNow.isPresent()) {
            alertSubmitter.submit(message);
        } else {
            metrics.grouped(category);
        }
    }

    private boolean scheduleFlush(String category) {
        try {
            scheduler.schedule(() -> this.flush(category),
                    properties.getAlert().getGroupWindowSeconds(), TimeUnit.SECONDS);
            return true;
        } catch (RejectedExecutionException e) {
            // 스케줄러 종료 중 - 묶지 않고 개별 발송으로 둔다.
            return false;
        }
    }

    private void flush(String category) {
        grouper.drain(category, () -> this.scheduleFlush(category))
                .ifPresent(alertSubmitter::submit);
    }
}

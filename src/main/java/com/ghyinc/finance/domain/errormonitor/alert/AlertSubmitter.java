package com.ghyinc.finance.domain.errormonitor.alert;

import com.ghyinc.finance.domain.errormonitor.detector.ErrorSpikeDetectionService;
import com.ghyinc.finance.domain.errormonitor.metrics.ErrorMonitorMetrics;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/**
 * 알림 1건을 alertExecutor로 넘기고, 발송하지 못했을 때의 보상을 맡는다.
 *
 * <p>제출이 거절되거나 발송 중 예외가 새어나오면(= @Recover가 처리하지 못한 경우) 알림에 포함된
 * 모든 errorType의 쿨다운을 해제해 다음 이벤트가 다시 알림을 일으킬 수 있게 하고, 실패로 집계한다.
 * 호출한 쪽으로는 Exception을 던지지 않는다. Error는 보상을 마친 뒤 다시 던진다.</p>
 */
@Slf4j
@Component
public class AlertSubmitter {
    private final ErrorAlertService alertService;
    private final ErrorSpikeDetectionService detectionService;
    private final ErrorMonitorMetrics metrics;
    private final Executor alertExecutor;

    public AlertSubmitter(
            ErrorAlertService alertService,
            ErrorSpikeDetectionService detectionService,
            ErrorMonitorMetrics metrics,
            @Qualifier("alertExecutor") Executor alertExecutor) {
        this.alertService = alertService;
        this.detectionService = detectionService;
        this.metrics = metrics;
        this.alertExecutor = alertExecutor;
    }

    public void submit(AlertMessage message) {
        try {
            alertExecutor.execute(() -> this.send(message));
        } catch (RejectedExecutionException e) {
            // alertExecutor 포화(Dooray 장애 등) - 발송 못 했으므로 cooldown 해제
            log.error("[ErrorMonitor] 알림 제출 실패(alertExecutor 포화). errorType={}", message.errorType(), e);
            this.compensate(message);
        }
    }

    public void send(AlertMessage message) {
        try {
            alertService.send(message);     // @Retryable/@Recover는 프록시를 통해 이 스레드 안에서 동작
        } catch (Exception | Error t) {
            // @Recover가 처리하지 못한 예외 - 쿨다운을 풀어 다음 이벤트가 재시도할 수 있게 한다.
            log.error("[ErrorMonitor] 알림 발송 중 예외. errorType={}", message.errorType(), t);
            this.compensate(message);
            if (t instanceof Error error) {
                throw error;
            }
        }
    }

    /**
     * 쿨다운 해제 + 실패 집계. 요약이면 포함된 모든 항목(상한 초과분 포함)을 풀고, 실패는 1건으로 센다.
     */
    private void compensate(AlertMessage message) {
        message.releasableDetections().forEach(detectionService::releaseCooldown);
        metrics.alertFailed(message.category());
    }
}

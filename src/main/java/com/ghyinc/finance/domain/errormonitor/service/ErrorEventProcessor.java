package com.ghyinc.finance.domain.errormonitor.service;

import com.ghyinc.finance.domain.errormonitor.alert.AlertMessage;
import com.ghyinc.finance.domain.errormonitor.alert.ErrorAlertService;
import com.ghyinc.finance.domain.errormonitor.config.ErrorMonitorProperties;
import com.ghyinc.finance.domain.errormonitor.detector.DetectionResult;
import com.ghyinc.finance.domain.errormonitor.detector.ErrorSpikeDetectionService;
import com.ghyinc.finance.domain.errormonitor.dto.ErrorEventCommand;
import com.ghyinc.finance.domain.errormonitor.entity.ErrorEvent;
import com.ghyinc.finance.domain.errormonitor.metrics.ErrorMonitorMetrics;
import com.ghyinc.finance.domain.errormonitor.repository.ErrorEventRepository;
import com.ghyinc.finance.domain.errormonitor.support.ErrorTypes;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/**
 * errorEventExecutor 스레드에서 실행된다. 호출부 트랜잭션과 완전히 분리되어 있으므로
 * 비즈니스 트랜잭션이 롤백되도 에러 이력은 남는다 (Outbox를 쓰지 않은 이유).
 * 감지를 저장보다 먼저 수행해야 감지 지연을 줄인다.
 *
 * <p>알림 발송은 alertExecutor로 넘기고 즉시 돌아온다. Dooray가 느리거나 재시도 중이어도
 * 이 스레드(수집/감지)는 막히지 않는다. 제출이 거절되거나 발송이 끝내 실패하면 감지 시점에 잡아둔
 * cooldown을 해제해서, 다음 에러 이벤트가 다시 발송을 시도할 수 있게 한다.</p>
 */
@Slf4j
@Component
public class ErrorEventProcessor {
    private final ErrorAlertService alertService;
    private final ErrorSpikeDetectionService detectionService;
    private final ErrorEventRepository errorEventRepository;
    private final ErrorMonitorProperties properties;
    private final ErrorMonitorMetrics metrics;
    private final Executor alertExecutor;

    public ErrorEventProcessor(
            ErrorAlertService alertService,
            ErrorSpikeDetectionService detectionService,
            ErrorEventRepository errorEventRepository,
            ErrorMonitorProperties properties,
            ErrorMonitorMetrics metrics,
            @Qualifier("alertExecutor") Executor alertExecutor) {
        this.alertService = alertService;
        this.detectionService = detectionService;
        this.errorEventRepository = errorEventRepository;
        this.properties = properties;
        this.metrics = metrics;
        this.alertExecutor = alertExecutor;
    }

    public void process(ErrorEventCommand command) {
        DetectionResult result = this.detect(command);

        if (result.fired()) {
            this.sendAsync(command, result);
        } else if (result.suppressed()) {
            metrics.suppressed(ErrorTypes.categoryOf(command.errorType()));
        }

        try {
            errorEventRepository.save(ErrorEvent.from(command, properties.getMessageMaxLength()));
        } catch (Exception e) {
            log.warn("[ErrorMonitor] 에러 이력 저장 실패. errorType={}", command.errorType(), e);
        }
    }

    private void sendAsync(ErrorEventCommand command, DetectionResult result) {
        AlertMessage message = AlertMessage.of(command, result, properties.getWindowSeconds());
        String category = ErrorTypes.categoryOf(command.errorType());

        try {
            alertExecutor.execute(() -> {
                try {
                    alertService.send(message);     // @Retryable/@Recover는 프록시를 통해 이 스레드 안에서 동작
                } catch (Throwable t) {
                    // @Recover가 처리하지 못한 예외 - 쿨다운을 풀어 다음 이벤트가 재시도할 수 있게 한다.
                    log.error("[ErrorMonitor] 알림 발송 중 예외. errorType={}", command.errorType(), t);
                    this.onAlertFailed(result, category);
                }
            });
        } catch (RejectedExecutionException e) {
            // alertExecutor 포화(Dooray 장애 등 ) - 발송 못 했으므로 cooldown 해제
            log.error("[ErrorMonitor] 알림 제출 실패(alertExecutor 포화). errorType={}", command.errorType());
            this.onAlertFailed(result, category);
        }
    }

    private void onAlertFailed(DetectionResult result, String category) {
        detectionService.releaseCooldown(result);
        metrics.alertFailed(category);
    }

    private DetectionResult detect(ErrorEventCommand command) {
        try {
            return detectionService.detect(command.errorType(), command.occurredAt());
        } catch (Exception e) {
            log.error("[ErrorMonitor] 감지 실패. errorType={}", command.errorType(), e);
            return DetectionResult.normal(command.errorType());
        }
    }
}

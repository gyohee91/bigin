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
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * errorEventExecutor 스레드에서 실행된다. 호출부 트랜잭션과 완전히 분리되어 있으므로
 * 비즈니스 트랜잭션이 롤백되도 에러 이력은 남는다 (Outbox를 쓰지 않은 이유).
 * 감지를 저장보다 먼저 수행해야 감지 지연을 줄인다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ErrorEventProcessor {
    private final ErrorAlertService alertService;
    private final ErrorSpikeDetectionService detectionService;
    private final ErrorEventRepository errorEventRepository;
    private final ErrorMonitorProperties properties;
    private final ErrorMonitorMetrics metrics;

    public void process(ErrorEventCommand command) {
        DetectionResult result = this.detect(command);

        if (result.fired()) {
            try {
                alertService.send(AlertMessage.of(command, result, properties.getWindowSeconds()));
            } catch (Exception e) {
                // alertExecutor 포화(TaskRejectedException) - 발송 못 했으므로 cooldown 해제
                log.error("[ErrorMonitor] 알림 제출 실패. errorType={}", command.errorType(), e);
                detectionService.releaseCooldown(result);
                metrics.alertFailed(ErrorTypes.categoryOf(command.errorType()));
            }
        } else if (result.suppressed()) {
            metrics.suppressed(ErrorTypes.categoryOf(command.errorType()));
        }

        try {
            errorEventRepository.save(ErrorEvent.from(command, properties.getMessageMaxLength()));
        } catch (Exception e) {
            log.warn("[ErrorMonitor] 에러 이력 저장 실패. errorType={}", command.errorType(), e);
        }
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

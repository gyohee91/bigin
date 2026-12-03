package com.ghyinc.finance.domain.errormonitor.service;

import com.ghyinc.finance.domain.errormonitor.alert.AlertDispatcher;
import com.ghyinc.finance.domain.errormonitor.alert.AlertMessage;
import com.ghyinc.finance.domain.errormonitor.config.ErrorMonitorProperties;
import com.ghyinc.finance.domain.errormonitor.detector.DetectionResult;
import com.ghyinc.finance.domain.errormonitor.detector.ErrorSpikeDetectionService;
import com.ghyinc.finance.domain.errormonitor.dto.ErrorEventCommand;
import com.ghyinc.finance.domain.errormonitor.entity.ErrorEvent;
import com.ghyinc.finance.domain.errormonitor.metrics.ErrorMonitorMetrics;
import com.ghyinc.finance.domain.errormonitor.support.ErrorTypes;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * errorEventExecutor 스레드에서 실행된다. 호출부 트랜잭션과 완전히 분리되어 있으므로
 * 비즈니스 트랜잭션이 롤백되도 에러 이력은 남는다 (Outbox를 쓰지 않은 이유).
 * 감지를 저장보다 먼저 수행해야 감지 지연을 줄인다.
 *
 * <p>알림은 AlertDispatcher에 넘기고 즉시 돌아온다. (카테고리 묶기, 비동기 발송, 실패 시 쿨다운 해제는 그쪽 책임)</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ErrorEventProcessor {
    private final AlertDispatcher alertDispatcher;
    private final ErrorSpikeDetectionService detectionService;
    private final ErrorMonitorProperties properties;
    private final ErrorMonitorMetrics metrics;
    private final ErrorEventWriter errorEventWriter;
    private final ErrorEventSampler errorEventSampler;

    public void process(ErrorEventCommand command) {
        DetectionResult result = this.detect(command);

        if (result.fired()) {
            try {
                alertDispatcher.dispatch(AlertMessage.of(command, result, properties.getWindowSeconds()));
            } catch (Exception e) {
                // dispatch는 던지지 않도록 만들어졌지만, 이력 저장까지 막히면 안 된다
                log.error("[ErrorMonitor] 알림 전달 실패. errorType={}", command.errorType(), e);
                detectionService.releaseCooldown(result);
            }
        } else if (result.suppressed()) {
            metrics.suppressed(ErrorTypes.categoryOf(command.errorType()));
        }

        try {
            // 상한을 넘으면 이력만 건너뛴다. 알림을 일으킨 이벤트는 항상 남긴다.
            boolean allowed = errorEventSampler.shouldPersist(command.errorType());
            if (allowed || result.fired()) {
                // 이력 큐에 넣기만 한다 - DB가 느리거나 죽어도 감지 스레드는 막히지 않는다
                errorEventWriter.enqueue(ErrorEvent.from(command, properties.getMessageMaxLength()));
            } else {
                metrics.persistSampledOut();
            }
        } catch (Exception e) {
            log.warn("[ErrorMonitor] 에러 이력 저장 실패. errorType={}", command.errorType(), e);
        }
    }

    private DetectionResult detect(ErrorEventCommand command) {
        try {
            return detectionService.detect(command.errorType(), command.occurredAt());
        } catch (Exception e) {
            // Redis / DB Fallback 모두 실패 - 이 이벤트는 감지되지 못한다. 대시보드에 보이도록 센다.
            metrics.detectionFailed(command.errorType());
            log.error("[ErrorMonitor] 감지 실패. errorType={}", command.errorType(), e);
            return DetectionResult.normal(command.errorType());
        }
    }
}

package com.ghyinc.finance.domain.errormonitor.service;

import com.ghyinc.finance.domain.errormonitor.config.ErrorMonitorProperties;
import com.ghyinc.finance.domain.errormonitor.detector.ErrorSpikeDetectionService;
import com.ghyinc.finance.domain.errormonitor.dto.ErrorEventCommand;
import com.ghyinc.finance.domain.errormonitor.enums.ErrorSource;
import com.ghyinc.finance.domain.errormonitor.metrics.ErrorMonitorMetrics;
import com.ghyinc.finance.domain.errormonitor.support.ErrorTypes;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/**
 * 호출 스레드(Tomcat, DB, CB 이벤트 스레드, Kafka consumer)에서는 executor 제출만 하고 즉시 반환한다.
 * 이 클래스는 어떤 경우에도 예외를 호출부로 던지지 않는다 - 모니터링 때문에 본 처리가 실패하면 안 된다.
 */
@Slf4j
@Component
public class ErrorEventRecorder {
    private final Executor errorEventExecutor;
    private final ErrorEventProcessor processor;
    private final ErrorMonitorProperties properties;
    private final ErrorMonitorMetrics metrics;

    /** 모니터링 파이프라인 자체의 CB는 기록하지 않는다 (재귀 방지) */
    private static final Set<String> EXCLUDED_CIRCUIT_BREAKERS = Set.of(ErrorSpikeDetectionService.REDIS_CB_NAME);

    public ErrorEventRecorder(
            @Qualifier("errorEventExecutor") Executor errorEventExecutor,
            ErrorEventProcessor processor,
            ErrorMonitorProperties properties,
            ErrorMonitorMetrics metrics
    ) {
        this.errorEventExecutor = errorEventExecutor;
        this.processor = processor;
        this.properties = properties;
        this.metrics = metrics;
    }

    public void recordServerError(Throwable e, int httpStatus, String path) {
        this.record(ErrorEventCommand.of(ErrorTypes.serverError(e), ErrorSource.HTTP, httpStatus, path, e.getMessage()));
    }

    public void recordCircuitOpen(String circuitBreakerName) {
        if (EXCLUDED_CIRCUIT_BREAKERS.contains(circuitBreakerName))
            return;
        this.record(ErrorEventCommand.of(ErrorTypes.circuitOpen(circuitBreakerName), ErrorSource.CIRCUIT_BREAKER,
                null, null, "CircuitBreaker OPEN: " + circuitBreakerName));
    }

    public void recordRetryExhausted(String retryName, Throwable last) {
        this.record(ErrorEventCommand.of(ErrorTypes.retryExhausted(retryName), ErrorSource.RETRY,
                null, null, last == null ? null : last.getMessage()));
    }

    public void recordDlq(String dlqTopic, String exceptionClass, String exceptionMessage) {
        this.record(ErrorEventCommand.of(ErrorTypes.dlq(dlqTopic), ErrorSource.DLQ,
                null, null, exceptionClass + ": " + exceptionMessage));
    }

    public void recordClient(String errorCode, String message, String path) {
        this.record(ErrorEventCommand.of(ErrorTypes.client(errorCode), ErrorSource.CLIENT, null, path, message));
    }

    void record(ErrorEventCommand command) {
        if (!properties.isEnabled()) return;
        metrics.received(command.source());
        try {
            errorEventExecutor.execute(() -> {
                try {
                    processor.process(command);
                } catch (Throwable t) {
                    log.error("[ErrorMonitor] 처리 중 예외. errorType={}", command.errorType(), t);
                }
            });
        } catch (RejectedExecutionException e) {
            metrics.dropped();
        }
    }
}

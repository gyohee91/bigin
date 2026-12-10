package com.ghyinc.finance.domain.errormonitor.service;

import com.ghyinc.finance.domain.errormonitor.config.ErrorMonitorProperties;
import com.ghyinc.finance.domain.errormonitor.detector.ErrorSpikeDetectionService;
import com.ghyinc.finance.domain.errormonitor.dto.ErrorEventCommand;
import com.ghyinc.finance.domain.errormonitor.enums.ErrorSource;
import com.ghyinc.finance.domain.errormonitor.metrics.ErrorMonitorMetrics;
import com.ghyinc.finance.domain.errormonitor.support.ErrorType;
import com.ghyinc.finance.domain.loan.enums.BusinessFailureType;
import com.ghyinc.finance.global.monitor.ErrorReporter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.Set;
import java.util.concurrent.Executor;

/**
 * 호출 스레드(Tomcat, DB, CB 이벤트 스레드, Kafka consumer)에서는 executor 제출만 하고 즉시 반환한다.
 * 이 클래스는 어떤 경우에도 예외를 호출부로 던지지 않는다 - 모니터링 때문에 본 처리가 실패하면 안 된다.
 */
@Slf4j
@Component
public class ErrorEventRecorder implements ErrorReporter {
    private final Executor errorEventExecutor;
    private final ErrorEventProcessor processor;
    private final ErrorMonitorProperties properties;
    private final ErrorMonitorMetrics metrics;
    private final Clock clock;

    /** 모니터링 파이프라인 자체의 CB는 기록하지 않는다 (재귀 방지) */
    private static final Set<String> EXCLUDED_CIRCUIT_BREAKERS = Set.of(ErrorSpikeDetectionService.REDIS_CB_NAME);

    public ErrorEventRecorder(
            @Qualifier("errorEventExecutor") Executor errorEventExecutor,
            ErrorEventProcessor processor,
            ErrorMonitorProperties properties,
            ErrorMonitorMetrics metrics,
            Clock clock
    ) {
        this.errorEventExecutor = errorEventExecutor;
        this.processor = processor;
        this.properties = properties;
        this.metrics = metrics;
        this.clock = clock;
    }

    @Override
    public void recordServerError(Throwable e, int httpStatus, String path) {
        this.record(this.command(ErrorType.serverError(e), ErrorSource.HTTP, httpStatus, path, e.getMessage()));
    }

    @Override
    public void recordCircuitOpen(String circuitBreakerName) {
        if (EXCLUDED_CIRCUIT_BREAKERS.contains(circuitBreakerName))
            return;
        this.record(this.command(ErrorType.circuitOpen(circuitBreakerName), ErrorSource.CIRCUIT_BREAKER,
                null, null, "CircuitBreaker OPEN: " + circuitBreakerName));
    }

    @Override
    public void recordRetryExhausted(String retryName, Throwable last) {
        this.record(this.command(ErrorType.retryExhausted(retryName), ErrorSource.RETRY,
                null, null, last == null ? null : last.getMessage()));
    }

    @Override
    public void recordDlq(String dlqTopic, String exceptionClass, String exceptionMessage) {
        this.record(this.command(ErrorType.dlq(dlqTopic), ErrorSource.DLQ,
                null, null, exceptionClass + ": " + exceptionMessage));
    }

    @Override
    public void recordClient(String errorCode, String message, String path) {
        this.record(this.command(ErrorType.client(errorCode), ErrorSource.CLIENT, null, path, message));
    }

    @Override
    public void recordJobFailure(String jobName, Throwable cause) {
        String message = (cause == null) ? "job failed"
                : cause.getClass().getSimpleName() + ": " + cause.getMessage();
        this.record(this.command(ErrorType.jobFailed(jobName), ErrorSource.JOB, null, null, message));
    }

    @Override
    public void recordBusinessFailure(BusinessFailureType event, String key, String message) {
        this.record(this.command(ErrorType.businessFailure(event, key), ErrorSource.BUSINESS, null, null, message));
    }


    private ErrorEventCommand command(ErrorType errorType, ErrorSource source, Integer httpStatus, String path, String message) {
        return ErrorEventCommand.of(clock, errorType, source, httpStatus, path, message);
    }

    void record(ErrorEventCommand command) {
        if (!properties.isEnabled()) return;
        // 다른 도구(APM)가 담당하는 카테고리는 수집하지 않는다
        if (!properties.isCategoryEnabled(command.errorType())) return;
        metrics.received(command.source());
        try {
            errorEventExecutor.execute(() -> {
                try {
                    processor.process(command);
                } catch (Throwable t) {
                    // 의도적으로 Throwable: 풀 스레드에서 새어 나간 Error가 로그 없이 사라지지 않게 한다.
                    // 호출부로는 어떤 경우에도 던지지 않는다 (모니터링 때문에 본 처리가 실패하면 안 됨)
                    log.error("[ErrorMonitor] 처리 중 예외. errorType={}", command.errorType(), t);
                }
            });
        } catch (Exception e) {
            metrics.dropped();
        }
    }
}

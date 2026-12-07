package com.ghyinc.finance.domain.errormonitor.service;

import com.ghyinc.finance.domain.errormonitor.alert.AlertDispatcher;
import com.ghyinc.finance.domain.errormonitor.alert.SingleAlert;
import com.ghyinc.finance.domain.errormonitor.config.ErrorMonitorProperties;
import com.ghyinc.finance.domain.errormonitor.detector.DetectionResult;
import com.ghyinc.finance.domain.errormonitor.detector.ErrorSpikeDetectionService;
import com.ghyinc.finance.domain.errormonitor.dto.ErrorEventCommand;
import com.ghyinc.finance.domain.errormonitor.entity.ErrorEvent;
import com.ghyinc.finance.domain.errormonitor.enums.DetectedBy;
import com.ghyinc.finance.domain.errormonitor.enums.ErrorSource;
import com.ghyinc.finance.domain.errormonitor.metrics.ErrorMonitorMetrics;
import com.ghyinc.finance.domain.errormonitor.detector.DetectionResult.Decision;
import com.ghyinc.finance.domain.errormonitor.support.ErrorType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ErrorEventProcessorTest {
    static final String ERROR_TYPE = "HTTP_5XX:NullPointerException";

    @Mock AlertDispatcher alertDispatcher;
    @Mock ErrorSpikeDetectionService detectionService;
    @Mock ErrorEventWriter errorEventWriter;
    @Mock ErrorMonitorMetrics metrics;
    @Mock ErrorEventSampler sampler;

    ErrorMonitorProperties properties = new ErrorMonitorProperties();
    ErrorEventProcessor processor;
    ErrorEventCommand command;

    @BeforeEach
    void setUp() {
        processor = new ErrorEventProcessor(alertDispatcher, detectionService, properties, metrics, errorEventWriter, sampler);
        command = ErrorEventCommand.of(ErrorType.of(ERROR_TYPE), ErrorSource.HTTP, 500, "/api/x", "boom");
        lenient().when(sampler.shouldPersist(any())).thenReturn(true);
    }

    private DetectionResult decision(Decision decision) {
        String token = decision == Decision.FIRED ? "token" : null;
        return new DetectionResult(decision, ErrorType.of(ERROR_TYPE), 12, 10, DetectedBy.REDIS, token);
    }

    @Test
    @DisplayName("FIRED 이면 감지 결과를 담은 AlertMessage 를 dispatcher 에 넘기고 이력도 저장한다")
    void fired_dispatchers() {
        DetectionResult fired = decision(DetectionResult.Decision.FIRED);
        when(detectionService.detect(any(), any())).thenReturn(fired);

        processor.process(command);

        ArgumentCaptor<SingleAlert> captor = ArgumentCaptor.forClass(SingleAlert.class);
        verify(alertDispatcher).dispatch(captor.capture());
        assertThat(captor.getValue().errorType().value()).isEqualTo(ERROR_TYPE);
        assertThat(captor.getValue().detection()).isSameAs(fired);
        assertThat(captor.getValue().windowSeconds()).isEqualTo(properties.getWindowSeconds());
        verify(errorEventWriter).enqueue(any(ErrorEvent.class));
    }

    @Test
    @DisplayName("dispatcher가 예외를 던져도 쿨다운을 해제하고 이력 저장은 계속한다")
    void sendThrows_releasesCooldownAndSwallows() {
        DetectionResult fired = decision(Decision.FIRED);
        when(detectionService.detect(any(), any())).thenReturn(fired);
        doThrow(new IllegalStateException("unexpected")).when(alertDispatcher).dispatch(any());

        assertThatCode(() -> processor.process(command)).doesNotThrowAnyException();

        verify(detectionService).releaseCooldown(fired);
        verify(errorEventWriter).enqueue(any(ErrorEvent.class));
    }

    @Test
    @DisplayName("SUPPRESSED 는 억제 메트릭만 올리고 알림 경로를 타지 않는다")
    void suppressed_onlyCounts() {
        when(detectionService.detect(any(), any())).thenReturn(decision(Decision.SUPPRESSED));

        processor.process(command);

        verify(metrics).suppressed("HTTP_5XX");
        verifyNoInteractions(alertDispatcher);
        verify(errorEventWriter).enqueue(any(ErrorEvent.class));
    }

    @Test
    @DisplayName("NORMAL 은 알림 없이 이력만 저장한다")
    void normal_onlySaves() {
        when(detectionService.detect(any(), any())).thenReturn(decision(Decision.NORMAL));

        processor.process(command);

        verifyNoInteractions(alertDispatcher);
        verify(errorEventWriter).enqueue(any(ErrorEvent.class));
    }

    @Test
    @DisplayName("감지가 예외를 던지면 NORMAL 로 보고 이력은 저장한다")
    void detectThrows_treatedAsNormal() {
        when(detectionService.detect(any(), any())).thenThrow(new RuntimeException("redis+db down"));

        assertThatCode(() -> processor.process(command)).doesNotThrowAnyException();

        verifyNoInteractions(alertDispatcher);
        verify(errorEventWriter).enqueue(any(ErrorEvent.class));
        verify(metrics).detectionFailed("HTTP_5XX");
    }

    @Test
    @DisplayName("이력 저장이 실패해도 예외가 전파되지 않는다")
    void saveThrows_isSwallowed() {
        when(detectionService.detect(any(), any())).thenReturn(decision(Decision.NORMAL));
        doThrow(new RuntimeException("db down")).when(errorEventWriter).enqueue(any());

        assertThatCode(() -> processor.process(command)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("상한을 넘어 샘플링되면 이력은 저장하지 않고 sampled_out으로 센다 (감지/억제 경로는 그대로)")
    void sampledOut_skipsPersistence() {
        when(detectionService.detect(any(), any())).thenReturn(decision(Decision.NORMAL));
        when(sampler.shouldPersist(ErrorType.of(ERROR_TYPE))).thenReturn(false);

        processor.process(command);

        verify(metrics).persistSampledOut();
        verify(errorEventWriter, never()).enqueue(any(ErrorEvent.class));
    }

    @Test
    @DisplayName("알림을 일으킨 FIRED 이벤트는 상한을 넘어도 항상 저장한다")
    void firedIsAlwaysPersisted() {
        when(detectionService.detect(any(), any())).thenReturn(decision(Decision.FIRED));
        when(sampler.shouldPersist(ErrorType.of(ERROR_TYPE))).thenReturn(false);

        processor.process(command);

        verify(alertDispatcher).dispatch(any(SingleAlert.class));
        verify(errorEventWriter).enqueue(any(ErrorEvent.class));
        verify(metrics, never()).persistSampledOut();
    }
}
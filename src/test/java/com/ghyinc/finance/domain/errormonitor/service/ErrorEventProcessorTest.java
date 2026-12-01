package com.ghyinc.finance.domain.errormonitor.service;

import com.ghyinc.finance.domain.errormonitor.alert.AlertMessage;
import com.ghyinc.finance.domain.errormonitor.alert.ErrorAlertService;
import com.ghyinc.finance.domain.errormonitor.config.ErrorMonitorProperties;
import com.ghyinc.finance.domain.errormonitor.detector.DetectionResult;
import com.ghyinc.finance.domain.errormonitor.detector.ErrorSpikeDetectionService;
import com.ghyinc.finance.domain.errormonitor.dto.ErrorEventCommand;
import com.ghyinc.finance.domain.errormonitor.entity.ErrorEvent;
import com.ghyinc.finance.domain.errormonitor.enums.DetectedBy;
import com.ghyinc.finance.domain.errormonitor.enums.ErrorSource;
import com.ghyinc.finance.domain.errormonitor.metrics.ErrorMonitorMetrics;
import com.ghyinc.finance.domain.errormonitor.repository.ErrorEventRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ErrorEventProcessorTest {
    static final String ERROR_TYPE = "HTTP_5XX:NullPointerException";

    @Mock
    ErrorAlertService alertService;

    @Mock
    ErrorSpikeDetectionService detectionService;

    @Mock
    ErrorEventRepository errorEventRepository;

    @Mock
    ErrorMonitorMetrics metrics;

    @Mock
    Executor alertExecutor;

    ErrorMonitorProperties properties = new ErrorMonitorProperties();
    ErrorEventProcessor processor;
    ErrorEventCommand command;

    @BeforeEach
    void setUp() {
        processor = new ErrorEventProcessor(alertService, detectionService, errorEventRepository,
                properties, metrics, alertExecutor);
        command = ErrorEventCommand.of(ERROR_TYPE, ErrorSource.HTTP, 500, "/api/x", "boom");
    }

    private DetectionResult decision(DetectionResult.Decision decision) {
        String token = decision == DetectionResult.Decision.FIRED ? "token" : null;
        return new DetectionResult(decision, ERROR_TYPE, 12, 10, DetectedBy.REDIS, token);
    }

    private Runnable captureSubmittedTask() {
        ArgumentCaptor<Runnable> captor = ArgumentCaptor.forClass(Runnable.class);
        verify(alertExecutor).execute(captor.capture());
        return captor.getValue();
    }

    @Test
    @DisplayName("FIRED 이면 알림을 alertExecutor 로 넘기기만 하고 그 자리에서 발송하지 않는다")
    void fired_submitsWithoutSendingInline() {
        DetectionResult fired = decision(DetectionResult.Decision.FIRED);
        when(detectionService.detect(any(), any())).thenReturn(fired);

        processor.process(command);

        verify(alertExecutor).execute(any(Runnable.class));
        verifyNoInteractions(alertService);
        verify(errorEventRepository).save(any(ErrorEvent.class));
    }

    @Test
    @DisplayName("제출된 작업이 실행되면 감지 결과를 담은 AlertMessage 로 발송한다")
    void submittedTask_sendsAlertMessage() {
        DetectionResult fired = decision(DetectionResult.Decision.FIRED);
        when(detectionService.detect(any(), any())).thenReturn(fired);
        processor.process(command);

        captureSubmittedTask().run();

        ArgumentCaptor<AlertMessage> captor = ArgumentCaptor.forClass(AlertMessage.class);
        verify(alertService).send(captor.capture());
        assertThat(captor.getValue().errorType()).isEqualTo(ERROR_TYPE);
        assertThat(captor.getValue().detection()).isSameAs(fired);
        assertThat(captor.getValue().windowSeconds()).isEqualTo(properties.getWindowSeconds());
        verify(metrics, never()).alertFailed(any());
    }

    @Test
    @DisplayName("alertExecutor 가 거절하면 쿨다운을 해제하고 failed 로 집계하며, 이력 저장은 계속된다")
    void rejected_releasesCooldown() {
        DetectionResult fired = decision(DetectionResult.Decision.FIRED);
        when(detectionService.detect(any(), any())).thenReturn(fired);
        doThrow(new RejectedExecutionException("full")).when(alertExecutor).execute(any());

        assertThatCode(() -> processor.process(command)).doesNotThrowAnyException();

        verify(detectionService).releaseCooldown(fired);
        verify(metrics).alertFailed("HTTP_5XX");
        verify(errorEventRepository).save(any(ErrorEvent.class));
    }

    @Test
    @DisplayName("발송 중 예외가 새어 나와도 워커 밖으로 전파되지 않고 쿨다운을 해제한다")
    void sendThrows_releasesCooldownAndSwallows() {
        DetectionResult fired = decision(DetectionResult.Decision.FIRED);
        when(detectionService.detect(any(), any())).thenReturn(fired);
        doThrow(new IllegalStateException("unexpected")).when(alertService).send(any());
        processor.process(command);
        Runnable task = captureSubmittedTask();

        assertThatCode(task::run).doesNotThrowAnyException();

        verify(detectionService).releaseCooldown(fired);
        verify(metrics).alertFailed("HTTP_5XX");
    }

    @Test
    @DisplayName("SUPPRESSED 는 억제 메트릭만 올리고 알림 경로를 타지 않는다")
    void suppressed_onlyCounts() {
        when(detectionService.detect(any(), any())).thenReturn(decision(DetectionResult.Decision.SUPPRESSED));

        processor.process(command);

        verify(metrics).suppressed("HTTP_5XX");
        verifyNoInteractions(alertExecutor, alertService);
        verify(errorEventRepository).save(any(ErrorEvent.class));
    }

    @Test
    @DisplayName("NORMAL 은 알림 없이 이력만 저장한다")
    void normal_onlySaves() {
        when(detectionService.detect(any(), any())).thenReturn(decision(DetectionResult.Decision.NORMAL));

        processor.process(command);

        verifyNoInteractions(alertExecutor, alertService);
        verify(errorEventRepository).save(any(ErrorEvent.class));
    }

    @Test
    @DisplayName("감지가 예외를 던지면 NORMAL 로 보고 이력은 저장한다")
    void detectThrows_treatedAsNormal() {
        when(detectionService.detect(any(), any())).thenThrow(new RuntimeException("redis+db down"));

        assertThatCode(() -> processor.process(command)).doesNotThrowAnyException();

        verifyNoInteractions(alertExecutor, alertService);
        verify(errorEventRepository).save(any(ErrorEvent.class));
    }

    @Test
    @DisplayName("이력 저장이 실패해도 예외가 전파되지 않는다")
    void saveThrows_isSwallowed() {
        when(detectionService.detect(any(), any())).thenReturn(decision(DetectionResult.Decision.NORMAL));
        doThrow(new RuntimeException("db down")).when(errorEventRepository).save(any());

        assertThatCode(() -> processor.process(command)).doesNotThrowAnyException();
    }
}
package com.ghyinc.finance.domain.errormonitor.alert;

import com.ghyinc.finance.domain.errormonitor.detector.DetectionResult;
import com.ghyinc.finance.domain.errormonitor.detector.ErrorSpikeDetectionService;
import com.ghyinc.finance.domain.errormonitor.enums.DetectedBy;
import com.ghyinc.finance.domain.errormonitor.metrics.ErrorMonitorMetrics;
import com.ghyinc.finance.domain.errormonitor.support.ErrorType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AlertSubmitterTest {
    static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    @Mock
    ErrorAlertService alertService;
    @Mock
    ErrorSpikeDetectionService detectionService;
    @Mock
    ErrorMonitorMetrics metrics;

    Executor directExecutor = Runnable::run;
    AlertSubmitter submitter;

    @BeforeEach
    void setUp() {
        submitter = new AlertSubmitter(alertService, detectionService, metrics, directExecutor);
    }

    private static SingleAlert msg(String errorType) {
        DetectionResult detection = new DetectionResult(DetectionResult.Decision.FIRED, ErrorType.of(errorType), 3, 1,
                DetectedBy.REDIS, "tok-" + errorType);
        return AlertMessage.builder()
                .detection(detection)
                .windowSeconds(60)
                .occurredAt(T0)
                .build();
    }

    @Test
    @DisplayName("발송에 성공하면 쿨다운은 그대로 두고 실패로 세지 않는다")
    void success_doesNotCompensate() {
        SingleAlert a = msg("CB_OPEN:A");

        submitter.submit(a);

        verify(alertService).send(a);
        verifyNoInteractions(detectionService);
        verify(metrics, never()).alertFailed(any());
    }

    @Test
    @DisplayName("개별 발송 중 예외가 새어 나오면 전파하지 않고 쿨다운을 해제한다")
    void sendThrows_releasesCooldown() {
        SingleAlert a = msg("CB_OPEN:A");
        doThrow(new IllegalStateException("unexpected")).when(alertService).send(any());

        assertThatCode(() -> submitter.submit(a)).doesNotThrowAnyException();

        verify(detectionService).releaseCooldown(a.detection());
        verify(metrics).alertFailed("CB_OPEN");
    }

    @Test
    @DisplayName("요약 발송이 실패하면 포함된 모든 errorType 과 상한 초과분의 쿨다운을 해제하고 failed 는 1건만 센다")
    void groupSendThrows_releasesAllMembersAndOmitted() {
        SingleAlert a = msg("CB_OPEN:A");
        SingleAlert b = msg("CB_OPEN:B");
        SingleAlert omitted = msg("CB_OPEN:C");
        AlertMessage group = AlertMessage.group(List.of(a, b), List.of(omitted.detection()));
        doThrow(new IllegalStateException("unexpected")).when(alertService).send(any());

        submitter.submit(group);

        verify(detectionService).releaseCooldown(a.detection());
        verify(detectionService).releaseCooldown(b.detection());
        verify(detectionService).releaseCooldown(omitted.detection());
        verify(metrics, times(1)).alertFailed("CB_OPEN");
    }

    @Test
    @DisplayName("alertExecutor 가 거절하면 쿨다운을 해제하고 failed 로 집계한다")
    void executorRejected_releasesCooldown() {
        Executor rejecting = r -> {
            throw new RejectedExecutionException("full");
        };
        submitter = new AlertSubmitter(alertService, detectionService, metrics, rejecting);
        SingleAlert a = msg("DLQ:topic");

        assertThatCode(() -> submitter.submit(a)).doesNotThrowAnyException();

        verify(detectionService).releaseCooldown(a.detection());
        verify(metrics).alertFailed("DLQ");
        verifyNoInteractions(alertService);
    }

    @Test
    @DisplayName("발송 중 Error 는 쿨다운을 해제한 뒤 다시 던진다")
    void sendError_releasesCooldownAndRethrows() {
        SingleAlert a = msg("CB_OPEN:A");
        doThrow(new AssertionError("fatal")).when(alertService).send(any());

        assertThatThrownBy(() -> submitter.submit(a)).isInstanceOf(AssertionError.class);

        verify(detectionService).releaseCooldown(a.detection());
        verify(metrics).alertFailed("CB_OPEN");
    }
}
package com.ghyinc.finance.domain.errormonitor.alert;

import com.ghyinc.finance.domain.errormonitor.detector.DetectionResult;
import com.ghyinc.finance.domain.errormonitor.detector.ErrorSpikeDetectionService;
import com.ghyinc.finance.domain.errormonitor.entity.ErrorAlertHistory;
import com.ghyinc.finance.domain.errormonitor.enums.AlertStatus;
import com.ghyinc.finance.domain.errormonitor.enums.DetectedBy;
import com.ghyinc.finance.domain.errormonitor.metrics.ErrorMonitorMetrics;
import com.ghyinc.finance.domain.errormonitor.repository.ErrorAlertHistoryRepository;
import com.ghyinc.finance.domain.errormonitor.support.ErrorType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.retry.annotation.EnableRetry;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@SpringJUnitConfig(ErrorAlertServiceTest.Config.class)
@TestPropertySource(properties = "error-monitor.alert.retry-delay-ms=10")
class ErrorAlertServiceTest {

    @Configuration
    @EnableRetry
    static class Config {
        @Bean AlertSender alertSender() {
            return mock(AlertSender.class);
        }
        @Bean ErrorAlertHistoryRepository historyRepository() {
            return mock(ErrorAlertHistoryRepository.class);
        }
        @Bean ErrorSpikeDetectionService detectionService() {
            return mock(ErrorSpikeDetectionService.class);
        }
        @Bean ErrorMonitorMetrics metrics() {
            return mock(ErrorMonitorMetrics.class);
        }

        @Bean
        Clock clock() {
            return Clock.systemUTC();
        }

        @Bean
        ErrorAlertService errorAlertService(AlertSender sender, ErrorAlertHistoryRepository repository,
                                            ErrorSpikeDetectionService detectionService, ErrorMonitorMetrics metrics, Clock clock) {
            return new ErrorAlertService(sender, repository, detectionService, metrics, clock);
        }
    }

    @Autowired ErrorAlertService errorAlertService;
    @Autowired AlertSender alertSender;
    @Autowired ErrorAlertHistoryRepository errorAlertHistoryRepository;
    @Autowired ErrorSpikeDetectionService detectionService;
    @Autowired ErrorMonitorMetrics metrics;

    SingleAlert message;

    @BeforeEach
    void setUp() {
        reset(alertSender, errorAlertHistoryRepository, detectionService, metrics);
        DetectionResult detection = new DetectionResult(
                DetectionResult.Decision.FIRED, ErrorType.of("HTTP_5XX:NullPointerException"), 12, 10, DetectedBy.REDIS, "token");
        message = AlertMessage.builder()
                .detection(detection)
                .windowSeconds(60)
                .occurredAt(Instant.now().minusSeconds(1))
                .requestId("req-1")
                .sampleMessage("boom")
                .build();
    }

    private List<ErrorAlertHistory> savedHistories() {
        ArgumentCaptor<List<ErrorAlertHistory>> captor = ArgumentCaptor.forClass(List.class);
        verify(errorAlertHistoryRepository).saveAll(captor.capture());
        return captor.getValue();
    }


    private ErrorAlertHistory savedHistory() {
        List<ErrorAlertHistory> histories = savedHistories();
        assertThat(histories).hasSize(1);
        return histories.get(0);
    }

    @Test
    @DisplayName("첫 시도에 성공하면 한 번만 발송하고 SENT 이력과 지연을 기록한다")
    void success_firstAttempt() {
        errorAlertService.send(message);

        verify(alertSender, times(1)).send(message);
        verify(metrics).alertSent(eq("HTTP_5XX"), any(Duration.class));
        verify(detectionService, never()).releaseCooldown(any());
        assertThat(savedHistory().getStatus()).isEqualTo(AlertStatus.SENT);
    }

    @Test
    @DisplayName("한 번 실패 후 재시도에서 성공하면 쿨다운을 유지한 채 SENT로 끝낸다")
    void retry_thenSuccess() {
        doThrow(new AlertSendException("일시 실패", null)).doNothing().when(alertSender).send(any());

        errorAlertService.send(message);

        verify(alertSender, times(2)).send(message);
        verify(detectionService, never()).releaseCooldown(any());
        verify(metrics, never()).alertFailed(any());
        assertThat(savedHistory().getStatus()).isEqualTo(AlertStatus.SENT);
    }

    @Test
    @DisplayName("3회 모두 실패이면 쿨다운을 해제하고 FAILED 이력을 남긴다")
    void retry_exhausted_releaseCooldown() {
        doThrow(new AlertSendException("Dooray 발송 실패: HTTP 500", null)).when(alertSender).send(message);

        errorAlertService.send(message);

        verify(alertSender, times(3)).send(message);
        verify(detectionService).releaseCooldown(message.detection());
        verify(metrics).alertFailed("HTTP_5XX");
        verify(metrics, never()).alertSent(any(), any());
        ErrorAlertHistory history = savedHistory();
        assertThat(history.getStatus()).isEqualTo(AlertStatus.FAILED);
        assertThat(history.getFailReason()).isEqualTo("Dooray 발송 실패: HTTP 500");
    }

    @Test
    @DisplayName("AlertSendException이 아닌 예외도 복구 경로를 타고, 메시지 대신 클래스명만 기록한다")
    void nonAlertSendException_isRecovered() {
        doThrow(new IllegalStateException("https://hook.example/SECRET-TOKEN")).when(alertSender).send(any());

        errorAlertService.send(message);

        verify(alertSender, times(1)).send(message);
        verify(detectionService).releaseCooldown(message.detection());
        verify(metrics).alertFailed("HTTP_5XX");
        ErrorAlertHistory errorAlertHistory = savedHistory();
        assertThat(errorAlertHistory.getStatus()).isEqualTo(AlertStatus.FAILED);
        assertThat(errorAlertHistory.getFailReason()).isEqualTo("IllegalStateException");
        assertThat(errorAlertHistory.getFailReason()).doesNotContain("SECRET-TOKEN");
    }

    @Test
    @DisplayName("발송은 성공했는데 이력 저장이 실패해도 재시도하지 않는다")
    void historySaveFailure_doesNotRetry() {
        when(errorAlertHistoryRepository.saveAll(any())).thenThrow(new RuntimeException("DB DOWN"));

        errorAlertService.send(message);

        verify(alertSender, times(1)).send(message);
        verify(detectionService, never()).releaseCooldown(any());
    }

    @Test
    @DisplayName("요약 발송이 최종 실패하면 이력에 안 남는 상한 초과 항목의 쿨다운도 해제한다")
    void recover_releasesOmittedDetections() {
        DetectionResult omitted = new DetectionResult(
                DetectionResult.Decision.FIRED, ErrorType.of("HTTP_5XX:Omitted"), 12, 10, DetectedBy.REDIS, "token-omitted");
        AlertMessage group = AlertMessage.group(java.util.List.of(message), java.util.List.of(omitted));
        doThrow(new AlertSendException("fail", null)).when(alertSender).send(any());

        errorAlertService.send(group);

        verify(detectionService).releaseCooldown(message.detection());
        verify(detectionService).releaseCooldown(omitted);
        verify(errorAlertHistoryRepository, times(1)).saveAll(any());   // 이력은 멤버 1건만
        assertThat(savedHistories()).hasSize(1);
    }

    @Test
    @DisplayName("영구 실패(4xx)는 재시도 없이 바로 복구 경로로 가서 쿨다운을 해제한다")
    void permanentFailure_notRetried() {
        doThrow(new AlertPermanentFailureException("Dooray 발송 실패: HTTP 404", null))
                .when(alertSender).send(any());

        errorAlertService.send(message);

        verify(alertSender, times(1)).send(message);
        verify(detectionService).releaseCooldown(message.detection());
        verify(metrics).alertFailed("HTTP_5XX");
        assertThat(savedHistory().getStatus()).isEqualTo(AlertStatus.FAILED);
    }

    @Test
    @DisplayName("묶음 발송은 멤버 전체를 한 번의 saveAll 로 저장한다 (멤버별 감지 지연 기록)")
    void group_savesAllMembersAtOnce() {
        SingleAlert second = SingleAlert.builder()
                .detection(new DetectionResult(DetectionResult.Decision.FIRED, ErrorType.of("HTTP_5XX:IllegalStateException"),
                        15, 10, DetectedBy.REDIS, "token-2"))
                .windowSeconds(60)
                .occurredAt(Instant.now().minusSeconds(5))
                .build();
        AlertMessage group = AlertMessage.group(List.of(message, second), List.of());

        errorAlertService.send(group);

        verify(errorAlertHistoryRepository, times(1)).saveAll(any());
        List<ErrorAlertHistory> histories = savedHistories();
        assertThat(histories).extracting(ErrorAlertHistory::getErrorType)
                .containsExactly("HTTP_5XX:NullPointerException", "HTTP_5XX:IllegalStateException");
        assertThat(histories).allSatisfy(h -> {
            assertThat(h.getStatus()).isEqualTo(AlertStatus.SENT);
            assertThat(h.getDetectionLatencyMs()).isNotNull();
        });
        assertThat(histories.get(1).getDetectionLatencyMs())
                .isGreaterThan(histories.get(0).getDetectionLatencyMs());   // 더 먼저 발생한 쪽 지연이 길다
    }
}

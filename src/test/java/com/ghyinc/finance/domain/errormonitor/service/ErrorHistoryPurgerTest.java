package com.ghyinc.finance.domain.errormonitor.service;

import com.ghyinc.finance.domain.errormonitor.config.ErrorMonitorProperties;
import com.ghyinc.finance.domain.errormonitor.metrics.ErrorMonitorMetrics;
import com.ghyinc.finance.domain.errormonitor.repository.ErrorAlertHistoryRepository;
import com.ghyinc.finance.domain.errormonitor.repository.ErrorEventRepository;
import com.ghyinc.finance.domain.errormonitor.support.ErrorMonitorTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Pageable;

import java.time.*;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ErrorHistoryPurgerTest {
    @Mock ErrorEventRepository errorEventRepository;
    @Mock ErrorAlertHistoryRepository errorAlertHistoryRepository;
    @Mock ErrorMonitorMetrics metrics;

    ErrorMonitorProperties properties = new ErrorMonitorProperties();
    ErrorHistoryPurger purger;

    static final Instant NOW = Instant.parse("2026-12-10T00:00:00Z");

    @BeforeEach
    void setUp() {
        properties.getRetention().setBatchSize(2);
        purger = new ErrorHistoryPurger(errorEventRepository, errorAlertHistoryRepository, properties, metrics,
                Clock.fixed(NOW, ErrorMonitorTime.ZONE));
    }

    @Test
    @DisplayName("보존 기간이 지난 행을 batchSize 단위로 반복해서 지운다")
    void deletesInBatches() {
        when(errorEventRepository.findIdsOccurredBefore(any(LocalDateTime.class), any(Pageable.class)))
                .thenReturn(List.of(1L, 2L), List.of(3L, 4L), List.of(5L));
        when(errorAlertHistoryRepository.findIdsCreatedBefore(any(LocalDateTime.class), any(Pageable.class)))
                .thenReturn(List.of());

        ErrorHistoryPurger.PurgeResult result = purger.purge(NOW);

        assertThat(result.events()).isEqualTo(5);
        verify(errorEventRepository).deleteAllByIdInBatch(List.of(1L, 2L));
        verify(errorEventRepository).deleteAllByIdInBatch(List.of(3L, 4L));
        verify(errorEventRepository).deleteAllByIdInBatch(List.of(5L));
        verify(metrics).retentionDeleted("event", 5);
    }

    @Test
    @DisplayName("컷오프는 이벤트 7일, 알림 이력은 30일 전이다")
    void cutoffs() {
        when(errorEventRepository.findIdsOccurredBefore(any(LocalDateTime.class), any(Pageable.class))).thenReturn(List.of());
        when(errorAlertHistoryRepository.findIdsCreatedBefore(any(LocalDateTime.class), any(Pageable.class))).thenReturn(List.of());

        purger.purge(NOW);

        ArgumentCaptor<LocalDateTime> event = ArgumentCaptor.forClass(LocalDateTime.class);
        ArgumentCaptor<LocalDateTime> history = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(errorEventRepository).findIdsOccurredBefore(event.capture(), any(Pageable.class));
        verify(errorAlertHistoryRepository).findIdsCreatedBefore(history.capture(), any(Pageable.class));
        assertThat(event.getValue())
                .isEqualTo(LocalDateTime.ofInstant(NOW.minus(Duration.ofDays(7)), ErrorMonitorTime.ZONE));
        assertThat(history.getValue())
                .isEqualTo(LocalDateTime.ofInstant(NOW.minus(Duration.ofDays(30)), ErrorMonitorTime.ZONE));
    }

    @Test
    @DisplayName("지울 것이 없으면 삭제와 메트릭을 건드리지 않는다")
    void nothingToDelete() {
        when(errorEventRepository.findIdsOccurredBefore(any(LocalDateTime.class), any(Pageable.class))).thenReturn(List.of());
        when(errorAlertHistoryRepository.findIdsCreatedBefore(any(LocalDateTime.class), any(Pageable.class))).thenReturn(List.of());

        purger.purge(NOW);

        verify(errorEventRepository, never()).deleteAllByIdInBatch(any());
        verify(metrics, never()).retentionDeleted(any(), anyInt());
    }

    @Test
    @DisplayName("한 번 실행의 최대 배치 수를 넘기지 않는다")
    void respectsMaxBatches() {
        properties.getRetention().setMaxBatchesPerRun(2);
        when(errorEventRepository.findIdsOccurredBefore(any(LocalDateTime.class), any(Pageable.class)))
                .thenReturn(List.of(1L, 2L));
        when(errorAlertHistoryRepository.findIdsCreatedBefore(any(LocalDateTime.class), any(Pageable.class)))
                .thenReturn(List.of());

        ErrorHistoryPurger.PurgeResult purgeResult = purger.purge(NOW);

        assertThat(purgeResult.events()).isEqualTo(4);
        verify(errorEventRepository, times(2)).deleteAllByIdInBatch(any());
    }

    @Test
    @DisplayName("이벤트 정리가 실패해도 이력 정리는 계속하고, 지금까지 지운 건수는 집계한다")
    void failureInOneTableDoesNotStopOther() {
        when(errorEventRepository.findIdsOccurredBefore(any(LocalDateTime.class), any(Pageable.class)))
                .thenReturn(List.of(1L, 2L))
                .thenThrow(new IllegalStateException("db down"));
        when(errorAlertHistoryRepository.findIdsCreatedBefore(any(LocalDateTime.class), any(Pageable.class)))
                .thenReturn(List.of(9L));

        assertThatCode(() -> purger.purge(NOW)).doesNotThrowAnyException();

        verify(metrics).retentionDeleted("event", 2);
        verify(errorAlertHistoryRepository).deleteAllByIdInBatch(List.of(9L));
        verify(metrics).retentionDeleted("alert_history", 1);
    }

    @Test
    @DisplayName("보존 일수가 0 이하면 해당 테이블은 지우지 않는다")
    void zeroDaysKeepsForever() {
        properties.getRetention().setEventDays(0);
        when(errorAlertHistoryRepository.findIdsCreatedBefore(any(LocalDateTime.class), any(Pageable.class))).thenReturn(List.of());

        purger.purge(NOW);

        verifyNoInteractions(errorEventRepository);
    }

    @Test
    @DisplayName("enabled=false 이면 스케줄 실행이 아무것도 하지 않는다")
    void disabled_skips() {
        properties.getRetention().setEnabled(false);

        purger.purgeScheduled();

        verifyNoInteractions(errorEventRepository, errorAlertHistoryRepository);
    }
}
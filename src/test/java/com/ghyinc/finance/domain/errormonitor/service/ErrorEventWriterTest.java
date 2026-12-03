package com.ghyinc.finance.domain.errormonitor.service;

import com.ghyinc.finance.domain.errormonitor.config.ErrorMonitorProperties;
import com.ghyinc.finance.domain.errormonitor.dto.ErrorEventCommand;
import com.ghyinc.finance.domain.errormonitor.entity.ErrorEvent;
import com.ghyinc.finance.domain.errormonitor.enums.ErrorSource;
import com.ghyinc.finance.domain.errormonitor.metrics.ErrorMonitorMetrics;
import com.ghyinc.finance.domain.errormonitor.repository.ErrorEventRepository;
import com.ghyinc.finance.domain.errormonitor.support.ErrorType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Queue;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ErrorEventWriterTest {
    @Mock ErrorEventRepository repository;
    @Mock ErrorMonitorMetrics metrics;

    ErrorMonitorProperties properties = new ErrorMonitorProperties();

    private ErrorEventWriter writer() {
        return new ErrorEventWriter(repository, properties, metrics);
    }

    private static ErrorEvent event(String message) {
        return ErrorEvent.from(
                ErrorEventCommand.of(ErrorType.of("HTTP_5XX:X"), ErrorSource.HTTP, 500, "/p", message), 500);
    }

    @BeforeEach
    void setUp() {
        properties.getPersist().setBatchSize(2);
    }

    @Test
    @DisplayName("생성 시 큐 깊이 게이지를 등록한다")
    void bindQueueGauge() {
        writer();

        verify(metrics).bindPersistQueue(any(Queue.class));
    }

    @Test
    @DisplayName("enqueue는 DB를 건들지 않는다 (감지 스레드가 막히지 않는다)")
    void enqueue_doesNotTouchDb() {
        ErrorEventWriter writer = writer();

        writer.enqueue(event("a"));

        verifyNoInteractions(repository);
    }

    @Test
    @DisplayName("flush는 쌓인 이벤트를 batchSize 단위로 나눠 saveAll한다 (순서 유지)")
    void flush_savesInBatches() {
        ErrorEventWriter writer = writer();
        for (String m : List.of("1", "2", "3", "4", "5"))   writer.enqueue(event(m));

        writer.flush();

        ArgumentCaptor<List<ErrorEvent>> captor = ArgumentCaptor.forClass(List.class);
        verify(repository, times(3)).saveAll(captor.capture());
        assertThat(captor.getAllValues()).extracting(List::size).containsExactly(2, 2, 1);
        assertThat(captor.getAllValues().get(0)).extracting(ErrorEvent::getMessage).containsExactly("1", "2");
    }

    @Test
    @DisplayName("큐가 비어있으면 DB를 건드리지 않는다")
    void flush_emptyQueue() {
        writer().flush();

        verifyNoInteractions(repository);
    }

    @Test
    @DisplayName("큐가 가득 차면 새 이벤트의 이력만 버리고 persist.dropped로 센다")
    void queueFull_dropsAndCounts() {
        properties.getPersist().setQueueCapacity(2);
        ErrorEventWriter writer = writer();

        writer.enqueue(event("1"));
        writer.enqueue(event("2"));
        writer.enqueue(event("3")); // 버려짐
        writer.enqueue(event("4")); // 버려짐

        verify(metrics, times(2)).persistDropped();
        writer.flush();
        ArgumentCaptor<List<ErrorEvent>> captor = ArgumentCaptor.forClass(List.class);
        verify(repository).saveAll(captor.capture());
        assertThat(captor.getValue()).extracting(ErrorEvent::getMessage).containsExactly("1", "2");
    }

    @Test
    @DisplayName("저장이 실패하면 그 배치는 버리고 failed로 세며, 나머지는 다음 틱에 시도한다")
    void saveFails_dropBatchAndKeepsRest() {
        ErrorEventWriter writer = writer();
        for (String m : List.of("1", "2", "3")) writer.enqueue(event(m));
        doThrow(new IllegalStateException("pool exhausted")).doReturn(List.of())
                .when(repository).saveAll(any());

        assertThatCode(writer::flush).doesNotThrowAnyException();

        verify(metrics).persistFailed(2);
        verify(repository, times(1)).saveAll(any());    // 실패 후 같은 틱에서 계속 두드리지 않는다

        writer.flush();     // 다음 틱: 남아있던 3번째가 저장된다
        verify(repository, times(2)).saveAll(any());
        verify(metrics, never()).persistFailed(1);
    }

    @Test
    @DisplayName("stop()은 남은 이력을 한 번 비운다")
    void stop_flushesRemaining() {
        ErrorEventWriter writer = writer();
        writer.enqueue(event("1"));

        writer.stop();

        verify(repository).saveAll(any());
    }

    @Test
    @DisplayName("start()하면 주기적으로 스스로 비운다")
    void start_flushesPeriodically() {
        properties.getPersist().setFlushIntervalMs(20);
        ErrorEventWriter writer = writer();
        writer.start();
        try {
            writer.enqueue(event("1"));

            verify(repository, timeout(3_000)).saveAll(any());
        } finally {
            writer.stop();
        }
    }
}
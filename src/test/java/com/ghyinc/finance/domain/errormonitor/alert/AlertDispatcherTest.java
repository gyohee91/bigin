package com.ghyinc.finance.domain.errormonitor.alert;

import com.ghyinc.finance.domain.errormonitor.config.ErrorMonitorProperties;
import com.ghyinc.finance.domain.errormonitor.detector.DetectionResult;
import com.ghyinc.finance.domain.errormonitor.detector.ErrorSpikeDetectionService;
import com.ghyinc.finance.domain.errormonitor.enums.DetectedBy;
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

import java.time.Instant;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AlertDispatcherTest {
    static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    @Mock
    ErrorAlertService alertService;
    @Mock
    ErrorSpikeDetectionService detectionService;
    @Mock
    ErrorMonitorMetrics metrics;
    @Mock
    ScheduledExecutorService scheduler;

    ErrorMonitorProperties properties = new ErrorMonitorProperties();
    Executor directExecutor = Runnable::run;
    AlertDispatcher dispatcher;

    @BeforeEach
    void setUp() {
        dispatcher = new AlertDispatcher(alertService, detectionService, metrics, properties, directExecutor, scheduler);
    }

    private static SingleAlert msg(String errorType) {
        DetectionResult detection = new DetectionResult(Decision.FIRED, ErrorType.of(errorType), 3, 1,
                DetectedBy.REDIS, "tok-" + errorType);
        return AlertMessage.builder().detection(detection).windowSeconds(60).occurredAt(T0).build();
    }

    /** index 번째로 예약된 flush 작업 */
    private Runnable scheduledFlush(int index) {
        ArgumentCaptor<Runnable> captor = ArgumentCaptor.forClass(Runnable.class);
        verify(scheduler, atLeastOnce()).schedule(captor.capture(), anyLong(), any(TimeUnit.class));
        return captor.getAllValues().get(index);
    }

    private List<AlertMessage> sent(int times) {
        ArgumentCaptor<AlertMessage> captor = ArgumentCaptor.forClass(AlertMessage.class);
        verify(alertService, times(times)).send(captor.capture());
        return captor.getAllValues();
    }

    @Test
    @DisplayName("group-window-seconds 가 0 이면 묶지 않고 매번 즉시 발송한다")
    void windowDisabled_sendsEachImmediately() {
        properties.getAlert().setGroupWindowSeconds(0);

        dispatcher.dispatch(msg("CB_OPEN:A"));
        dispatcher.dispatch(msg("CB_OPEN:B"));

        sent(2);
        verifyNoInteractions(scheduler);
    }

    @Test
    @DisplayName("카테고리의 첫 알림은 즉시 발송되고, 윈도우 동안의 알림은 보내지 않고 쌓는다")
    void firstSendsImmediately_restBuffered() {
        dispatcher.dispatch(msg("CB_OPEN:A"));
        dispatcher.dispatch(msg("CB_OPEN:B"));
        dispatcher.dispatch(msg("CB_OPEN:C"));

        List<AlertMessage> sent = sent(1);
        assertThat(sent.get(0).errorType().value()).isEqualTo("CB_OPEN:A");
        verify(scheduler).schedule(any(Runnable.class), eq(10L), eq(TimeUnit.SECONDS));
        verify(metrics, times(2)).grouped("CB_OPEN");
    }

    @Test
    @DisplayName("카테고리가 다르면 윈도우도 따로 연다")
    void categoriesAreIndependent() {
        dispatcher.dispatch(msg("CB_OPEN:A"));
        dispatcher.dispatch(msg("DLQ:topic"));

        sent(2);
        verify(scheduler, times(2)).schedule(any(Runnable.class), anyLong(), any(TimeUnit.class));
        verify(metrics, never()).grouped(any());
    }

    @Test
    @DisplayName("윈도우가 끝나면 쌓인 알림을 요약 1건으로 보낸다")
    void flush_sendsGroupedSummary() {
        dispatcher.dispatch(msg("CB_OPEN:A"));
        dispatcher.dispatch(msg("CB_OPEN:B"));
        dispatcher.dispatch(msg("CB_OPEN:C"));

        scheduledFlush(0).run();

        GroupAlert summary = (GroupAlert) sent(2).get(1);
        assertThat(summary.members()).extracting(m -> m.errorType().value())
                .containsExactly("CB_OPEN:B", "CB_OPEN:C");
        assertThat(summary.omittedCount()).isZero();
    }

    @Test
    @DisplayName("쌓인 것이 1건이면 요약이 아니라 개별 알림으로 보낸다")
    void flush_singleIsSentAsIs() {
        dispatcher.dispatch(msg("CB_OPEN:A"));
        dispatcher.dispatch(msg("CB_OPEN:B"));

        scheduledFlush(0).run();

        AlertMessage second = sent(2).get(1);
        assertThat(second).isInstanceOf(SingleAlert.class);
        assertThat(second.errorType().value()).isEqualTo("CB_OPEN:B");
    }

    @Test
    @DisplayName("윈도우 동안 아무것도 안 쌓였으면 윈도우를 닫고, 다음 알림은 다시 즉시 발송된다")
    void flush_emptyClosesWindow() {
        dispatcher.dispatch(msg("CB_OPEN:A"));

        scheduledFlush(0).run();
        dispatcher.dispatch(msg("CB_OPEN:B"));

        sent(2);
        verify(scheduler, times(2)).schedule(any(Runnable.class), anyLong(), any(TimeUnit.class));
    }

    @Test
    @DisplayName("요약을 보낸 뒤에는 윈도우를 한 번 더 유지해, 이어지는 알림도 묶는다")
    void flush_rearmsWindow() {
        dispatcher.dispatch(msg("CB_OPEN:A"));
        dispatcher.dispatch(msg("CB_OPEN:B"));
        scheduledFlush(0).run();                    // B 발송 + 재예약

        dispatcher.dispatch(msg("CB_OPEN:C"));      // 아직 윈도우 안 -> 버퍼링

        sent(2);                                    // A, B 만 나갔다
        scheduledFlush(1).run();
        assertThat(sent(3).get(2).errorType().value()).isEqualTo("CB_OPEN:C");
    }

    @Test
    @DisplayName("group-max-members 를 넘으면 목록에는 넣지 않고 omittedCount 로만 센다")
    void overflow_isCounted() {
        properties.getAlert().setGroupMaxMembers(2);

        for (String type : List.of("A", "B", "C", "D", "E")) {
            dispatcher.dispatch(msg("CB_OPEN:" + type));
        }
        scheduledFlush(0).run();

        GroupAlert summary = (GroupAlert) sent(2).get(1);
        assertThat(summary.members()).extracting(m -> m.errorType().value())
                .containsExactly("CB_OPEN:B", "CB_OPEN:C");
        assertThat(summary.omittedCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("상한 초과분도 요약 발송이 실패하면 쿨다운을 해제한다 (알림에는 안 나가도 쿨다운은 잡혀 있다)")
    void groupSendThrows_releasesOmittedMembersToo() {
        properties.getAlert().setGroupMaxMembers(2);
        SingleAlert a = msg("CB_OPEN:A");
        SingleAlert b = msg("CB_OPEN:B");
        SingleAlert c = msg("CB_OPEN:C");
        SingleAlert d = msg("CB_OPEN:D");
        SingleAlert e = msg("CB_OPEN:E");
        doNothing().doThrow(new IllegalStateException("unexpected")).when(alertService).send(any());

        for (SingleAlert m : List.of(a, b, c, d, e)) {
            dispatcher.dispatch(m);
        }
        scheduledFlush(0).run();

        verify(detectionService).releaseCooldown(b.detection());
        verify(detectionService).releaseCooldown(c.detection());
        verify(detectionService).releaseCooldown(d.detection());     // 상한 초과
        verify(detectionService).releaseCooldown(e.detection());     // 상한 초과
        verify(detectionService, never()).releaseCooldown(a.detection());
        verify(metrics, times(1)).alertFailed("CB_OPEN");
    }

    @Test
    @DisplayName("상한 초과분만 남아도(멤버 1건 + 초과) 요약으로 보내고, omittedCount 와 감지 결과가 일치한다")
    void overflow_keepsDetections() {
        properties.getAlert().setGroupMaxMembers(1);

        for (String type : List.of("A", "B", "C", "D")) {
            dispatcher.dispatch(msg("CB_OPEN:" + type));
        }
        scheduledFlush(0).run();

        GroupAlert summary = (GroupAlert) sent(2).get(1);
        assertThat(summary.omittedCount()).isEqualTo(2);
        assertThat(summary.omittedDetections()).extracting(d -> d.errorType().value())
                .containsExactly("CB_OPEN:C", "CB_OPEN:D");
    }

    @Test
    @DisplayName("스케줄러가 거절하면 묶지 않고 개별 발송한다")
    void schedulerRejected_sendsIndividually() {
        when(scheduler.schedule(any(Runnable.class), anyLong(), any(TimeUnit.class)))
                .thenThrow(new RejectedExecutionException("shutdown"));

        dispatcher.dispatch(msg("CB_OPEN:A"));
        dispatcher.dispatch(msg("CB_OPEN:B"));

        sent(2);
        verify(metrics, never()).grouped(any());
    }

    @Test
    @DisplayName("개별 발송 중 예외가 새어 나오면 전파하지 않고 쿨다운을 해제한다")
    void sendThrows_releasesCooldown() {
        SingleAlert a = msg("CB_OPEN:A");
        doThrow(new IllegalStateException("unexpected")).when(alertService).send(any());

        assertThatCode(() -> dispatcher.dispatch(a)).doesNotThrowAnyException();

        verify(detectionService).releaseCooldown(a.detection());
        verify(metrics).alertFailed("CB_OPEN");
    }

    @Test
    @DisplayName("요약 발송이 실패하면 포함된 모든 errorType 의 쿨다운을 해제하고 failed 는 1건만 센다")
    void groupSendThrows_releasesAllMembers() {
        SingleAlert a = msg("CB_OPEN:A");
        SingleAlert b = msg("CB_OPEN:B");
        SingleAlert c = msg("CB_OPEN:C");
        doNothing().doThrow(new IllegalStateException("unexpected")).when(alertService).send(any());

        dispatcher.dispatch(a);
        dispatcher.dispatch(b);
        dispatcher.dispatch(c);
        scheduledFlush(0).run();

        verify(detectionService).releaseCooldown(b.detection());
        verify(detectionService).releaseCooldown(c.detection());
        verify(detectionService, never()).releaseCooldown(a.detection());
        verify(metrics, times(1)).alertFailed("CB_OPEN");
    }

    @Test
    @DisplayName("alertExecutor 가 거절하면 쿨다운을 해제하고 failed 로 집계한다")
    void executorRejected_releasesCooldown() {
        Executor rejecting = r -> {
            throw new RejectedExecutionException("full");
        };
        dispatcher = new AlertDispatcher(alertService, detectionService, metrics, properties, rejecting, scheduler);
        SingleAlert a = msg("DLQ:topic");

        assertThatCode(() -> dispatcher.dispatch(a)).doesNotThrowAnyException();

        verify(detectionService).releaseCooldown(a.detection());
        verify(metrics).alertFailed("DLQ");
        verifyNoInteractions(alertService);
    }

    @Test
    @DisplayName("flush 중 예외가 나도 윈도우를 닫아, 다음 알림이 다시 즉시 발송된다")
    void flushFails_closesWindow() {
        when(scheduler.schedule(any(Runnable.class), anyLong(), any(TimeUnit.class)))
                .thenReturn(null)                                     // 첫 알림의 윈도우
                .thenThrow(new IllegalStateException("boom"))         // flush 의 재예약
                .thenReturn(null);                                    // 이후

        dispatcher.dispatch(msg("CB_OPEN:A"));
        dispatcher.dispatch(msg("CB_OPEN:B"));
        scheduledFlush(0).run();                                      // 예외가 새지 않아야 한다
        dispatcher.dispatch(msg("CB_OPEN:C"));                        // 윈도우가 닫혔으므로 즉시 발송

        assertThat(sent(3)).extracting(m -> m.errorType().value())
                .containsExactly("CB_OPEN:A", "CB_OPEN:B", "CB_OPEN:C");
    }

    @Test
    @DisplayName("flush 중 Error 는 윈도우를 닫은 뒤 다시 던진다")
    void flushError_closesWindowAndRethrows() {
        when(scheduler.schedule(any(Runnable.class), anyLong(), any(TimeUnit.class)))
                .thenReturn(null)
                .thenThrow(new AssertionError("fatal"))
                .thenReturn(null);

        dispatcher.dispatch(msg("CB_OPEN:A"));
        dispatcher.dispatch(msg("CB_OPEN:B"));

        assertThatThrownBy(() -> scheduledFlush(0).run()).isInstanceOf(AssertionError.class);
        dispatcher.dispatch(msg("CB_OPEN:C"));

        assertThat(sent(2)).extracting(m -> m.errorType().value())
                .containsExactly("CB_OPEN:A", "CB_OPEN:C");           // B 는 Error 로 발송 전에 중단
    }

    @Test
    @DisplayName("발송 중 Error 는 쿨다운을 해제한 뒤 다시 던진다")
    void sendError_releasesCooldownAndRethrows() {
        SingleAlert a = msg("CB_OPEN:A");
        doThrow(new AssertionError("fatal")).when(alertService).send(any());

        assertThatThrownBy(() -> dispatcher.dispatch(a)).isInstanceOf(AssertionError.class);

        verify(detectionService).releaseCooldown(a.detection());
        verify(metrics).alertFailed("CB_OPEN");
    }
}
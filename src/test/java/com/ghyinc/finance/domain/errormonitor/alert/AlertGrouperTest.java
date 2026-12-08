package com.ghyinc.finance.domain.errormonitor.alert;

import com.ghyinc.finance.domain.errormonitor.config.ErrorMonitorProperties;
import com.ghyinc.finance.domain.errormonitor.detector.DetectionResult;
import com.ghyinc.finance.domain.errormonitor.enums.DetectedBy;
import com.ghyinc.finance.domain.errormonitor.support.ErrorType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AlertGrouperTest {
    static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    ErrorMonitorProperties properties = new ErrorMonitorProperties();
    AlertGrouper grouper;
    AtomicInteger armCalls = new AtomicInteger();
    BooleanSupplier arm = () -> {
        armCalls.incrementAndGet();
        return true;
    };

    @BeforeEach
    void setUp() {
        grouper = new AlertGrouper(properties);
    }

    private static SingleAlert msg(String errorType) {
        DetectionResult detection = new DetectionResult(DetectionResult.Decision.FIRED, ErrorType.of(errorType), 3, 1,
                DetectedBy.REDIS, "tok-" + errorType);
        return AlertMessage.builder().detection(detection).windowSeconds(60).occurredAt(T0).build();
    }

    @Test
    @DisplayName("카테고리의 첫 알림은 바로 돌려주고 윈도우를 연다")
    void firstOffer_returnsNowAndArms() {
        SingleAlert a = msg("CB_OPEN:A");

        Optional<SingleAlert> now = grouper.offer(a, arm);

        assertThat(now).containsSame(a);
        assertThat(armCalls).hasValue(1);
    }

    @Test
    @DisplayName("윈도우가 열려 있으면 쌓기만 하고 타이머를 다시 걸지 않는다")
    void whileOpen_buffers() {
        grouper.offer(msg("CB_OPEN:A"), arm);

        Optional<SingleAlert> now = grouper.offer(msg("CB_OPEN:B"), arm);

        assertThat(now).isEmpty();
        assertThat(armCalls).hasValue(1);
        assertThat(grouper.pendingCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("타이머를 걸지 못하면 윈도우를 열지 않아 다음 알림도 바로 나간다")
    void armRejected_keepsClosed() {
        BooleanSupplier rejected = () -> false;

        assertThat(grouper.offer(msg("CB_OPEN:A"), rejected)).isPresent();
        assertThat(grouper.offer(msg("CB_OPEN:B"), rejected)).isPresent();
        assertThat(grouper.pendingCount()).isZero();
    }

    @Test
    @DisplayName("카테고리가 다르면 윈도우도 따로 연다")
    void categoriesAreIndependent() {
        assertThat(grouper.offer(msg("CB_OPEN:A"), arm)).isPresent();
        assertThat(grouper.offer(msg("DLQ:topic"), arm)).isPresent();
        assertThat(armCalls).hasValue(2);
    }

    @Test
    @DisplayName("drain 은 쌓인 알림을 요약 1건으로 꺼내고, 윈도우를 다시 연다")
    void drain_returnsSummaryAndRearms() {
        grouper.offer(msg("CB_OPEN:A"), arm);
        grouper.offer(msg("CB_OPEN:B"), arm);
        grouper.offer(msg("CB_OPEN:C"), arm);

        GroupAlert summary = (GroupAlert) grouper.drain("CB_OPEN", arm).orElseThrow();

        assertThat(summary.members()).extracting(m -> m.errorType().value())
                .containsExactly("CB_OPEN:B", "CB_OPEN:C");
        assertThat(summary.omittedCount()).isZero();
        assertThat(armCalls).hasValue(2);                                   // offer 1회 + 재예약 1회
        assertThat(grouper.offer(msg("CB_OPEN:D"), arm)).isEmpty();          // 윈도우가 이어진다
    }

    @Test
    @DisplayName("쌓인 것이 1건이면 요약이 아니라 개별 알림으로 꺼낸다")
    void drain_singleAsIs() {
        grouper.offer(msg("CB_OPEN:A"), arm);
        grouper.offer(msg("CB_OPEN:B"), arm);

        AlertMessage drained = grouper.drain("CB_OPEN", arm).orElseThrow();

        assertThat(drained).isInstanceOf(SingleAlert.class);
        assertThat(drained.errorType().value()).isEqualTo("CB_OPEN:B");
    }

    @Test
    @DisplayName("아무것도 안 쌓였으면 비어 있는 결과를 주고 윈도우를 닫는다")
    void drain_emptyClosesWindow() {
        grouper.offer(msg("CB_OPEN:A"), arm);

        assertThat(grouper.drain("CB_OPEN", arm)).isEmpty();
        assertThat(grouper.offer(msg("CB_OPEN:B"), arm)).isPresent();        // 다시 바로 나간다
    }

    @Test
    @DisplayName("알 수 없는 카테고리를 drain 하면 비어 있다")
    void drain_unknownCategory() {
        assertThat(grouper.drain("NOPE", arm)).isEmpty();
    }

    @Test
    @DisplayName("group-max-members 를 넘으면 목록에는 넣지 않고 omitted 로 센다")
    void overflow_isOmitted() {
        properties.getAlert().setGroupMaxMembers(2);
        for (String type : List.of("A", "B", "C", "D", "E")) {
            grouper.offer(msg("CB_OPEN:" + type), arm);
        }

        GroupAlert summary = (GroupAlert) grouper.drain("CB_OPEN", arm).orElseThrow();

        assertThat(summary.members()).extracting(m -> m.errorType().value())
                .containsExactly("CB_OPEN:B", "CB_OPEN:C");
        assertThat(summary.omittedDetections()).extracting(d -> d.errorType().value())
                .containsExactly("CB_OPEN:D", "CB_OPEN:E");
    }

    @Test
    @DisplayName("재예약이 Exception 으로 실패하면 윈도우를 닫되, 꺼낸 알림은 돌려준다")
    void drain_rearmThrowsException_returnsMessageAndCloses() {
        grouper.offer(msg("CB_OPEN:A"), arm);
        grouper.offer(msg("CB_OPEN:B"), arm);
        BooleanSupplier boom = () -> {
            throw new IllegalStateException("boom");
        };

        Optional<AlertMessage> drained = grouper.drain("CB_OPEN", boom);

        assertThat(drained).isPresent();
        assertThat(grouper.offer(msg("CB_OPEN:C"), arm)).isPresent();        // 윈도우가 닫혔다
    }

    @Test
    @DisplayName("재예약이 Error 로 실패하면 윈도우를 닫고 다시 던진다")
    void drain_rearmThrowsError_closesAndRethrows() {
        grouper.offer(msg("CB_OPEN:A"), arm);
        grouper.offer(msg("CB_OPEN:B"), arm);
        BooleanSupplier fatal = () -> {
            throw new AssertionError("fatal");
        };

        assertThatThrownBy(() -> grouper.drain("CB_OPEN", fatal)).isInstanceOf(AssertionError.class);

        assertThat(grouper.offer(msg("CB_OPEN:C"), arm)).isPresent();        // 윈도우가 닫혔다
    }

    @Test
    @DisplayName("drainAll 은 모든 카테고리의 버퍼를 꺼내고 윈도우를 닫는다")
    void drainAll_collectsAllCategoriesAndCloses() {
        grouper.offer(msg("CB_OPEN:A"), arm);
        grouper.offer(msg("CB_OPEN:B"), arm);
        grouper.offer(msg("CB_OPEN:C"), arm);
        grouper.offer(msg("DLQ:topic"), arm);
        grouper.offer(msg("DLQ:other"), arm);

        List<AlertMessage> remaining = grouper.drainAll();

        assertThat(remaining).hasSize(2);
        assertThat(remaining).extracting(AlertMessage::category)
                .containsExactlyInAnyOrder("CB_OPEN", "DLQ");
        assertThat(grouper.pendingCount()).isZero();
        assertThat(grouper.offer(msg("CB_OPEN:D"), arm)).isPresent();       // 윈도우가 닫혔다
    }

    @Test
    @DisplayName("drainAll 은 타이머를 다시 걸지 않고, 쌓인 것이 없으면 비어 있다")
    void drainAll_doesNotRearm_andEmptyWhenNothing() {
        assertThat(grouper.drainAll()).isEmpty();

        grouper.offer(msg("CB_OPEN:A"), arm);
        grouper.offer(msg("CB_OPEN:B"), arm);
        int armedBefore = armCalls.get();

        grouper.drainAll();

        assertThat(armCalls).hasValue(armedBefore);
    }
}
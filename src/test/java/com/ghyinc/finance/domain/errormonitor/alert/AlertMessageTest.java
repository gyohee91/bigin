package com.ghyinc.finance.domain.errormonitor.alert;

import com.ghyinc.finance.domain.errormonitor.detector.DetectionResult;
import com.ghyinc.finance.domain.errormonitor.enums.DetectedBy;
import com.ghyinc.finance.domain.errormonitor.support.ErrorType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AlertMessageTest {
    static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");

    private static DetectionResult detection(String type) {
        return new DetectionResult(DetectionResult.Decision.FIRED, ErrorType.of(type), 3, 1, DetectedBy.REDIS, "tok-"+type);
    }

    private static SingleAlert single(String type, Instant occurredAt) {
        return SingleAlert.builder()
                .detection(detection(type)).windowSeconds(60)
                .occurredAt(occurredAt)
                .requestId("req-" + type)
                .sampleMessage("m-" + type)
                .build();
    }

    @Test
    @DisplayName("개별 알림의 members/releasable 은 자기 자신 하나다")
    void single_isItsOwnMember() {
        SingleAlert a = single("CB_OPEN:A", T0);

        assertThat(a.members()).containsExactly(a);
        assertThat(a.releasableDetections()).containsExactly(a.detection());
    }

    @Test
    @DisplayName("묶음의 대표값은 첫 멤버, 발생 시각은 멤버 중 가장 이른 것이다")
    void group_representativeAndEarliest() {
        SingleAlert first = single("CB_OPEN:A", T0.plusSeconds(5));
        SingleAlert second = single("CB_OPEN:B", T0);

        GroupAlert group = AlertMessage.group(List.of(first, second), List.of());

        assertThat(group.representative()).isEqualTo(first);
        assertThat(group.errorType()).isEqualTo(ErrorType.of("CB_OPEN:A"));
        assertThat(group.requestId()).isEqualTo("req-CB_OPEN:A");
        assertThat(group.occurredAt()).isEqualTo(T0);
        assertThat(group.members()).containsExactly(first, second);
    }

    @Test
    @DisplayName("상한 초과분은 members 에는 없고 omittedCount/releasable 에만 반영된다")
    void group_omitted() {
        SingleAlert a = single("CB_OPEN:A", T0);
        DetectionResult omitted = detection("CB_OPEN:Z");

        GroupAlert group = AlertMessage.group(List.of(a), List.of(omitted));

        assertThat(group.omittedCount()).isEqualTo(1);
        assertThat(group.members()).containsExactly(a);
        assertThat(group.releasableDetections()).containsExactly(a.detection(), omitted);
    }

    @Test
    @DisplayName("멤버가 없는 묶음은 만들 수 없다")
    void group_requiresMember() {
        assertThatThrownBy(() -> AlertMessage.group(List.of(), List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
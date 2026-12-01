package com.ghyinc.finance.domain.errormonitor.alert;

import com.ghyinc.finance.domain.errormonitor.detector.DetectionResult;
import com.ghyinc.finance.domain.errormonitor.dto.ErrorEventCommand;
import lombok.Builder;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * 알림 1건. 같은 카테고리 알림을 묶은 요약이면 grouped에 맴버(개별 알림)가 들어 있다.
 * 요약일 때 detection/requestId/sampleMessage는 대표(첫 맴버)의 것으로, occurredAt은 맴버 중 가장 이른 시각이다.
 * @param detection
 * @param windowSeconds
 * @param occurredAt
 * @param requestId
 * @param sampleMessage
 * @param grouped
 * @param omittedCount
 */
@Builder
public record AlertMessage(
        DetectionResult detection,
        int windowSeconds,
        Instant occurredAt,     // 임계값을 넘긴 이벤트의 발생 시각 → 감지 지연 측정 기준
        String requestId,
        String sampleMessage,
        List<AlertMessage> grouped, // 요약일 때만 존재
        int omittedCount            // 요약에서 상한(group-max-members) 초과로 목록에서 빠진 항목 수
) {
    public static AlertMessage of(ErrorEventCommand command, DetectionResult detection, int windowSeconds) {
        return AlertMessage.builder()
                .detection(detection)
                .windowSeconds(windowSeconds)
                .occurredAt(command.occurredAt())
                .requestId(command.requestId())
                .sampleMessage(command.message())
                .build();
    }

    /**
     * 같은 카테고리의 개별 알림 여러 건을 하나의 요약 알림으로 만든다.
     */
    public static AlertMessage group(List<AlertMessage> members, int omittedCount) {
        AlertMessage primary = members.get(0);
        Instant earliest = members.stream()
                .map(AlertMessage::occurredAt)
                .min(Comparator.naturalOrder())
                .orElse(primary.occurredAt());
        return new AlertMessage(primary.detection(), primary.windowSeconds(), earliest,
                primary.requestId(), primary.sampleMessage(), List.copyOf(members), omittedCount);
    }

    public String errorType() {
        return detection.errorType();
    }

    public boolean isGroup() {
        return Objects.nonNull(grouped) && !grouped.isEmpty();
    }

    /**
     * 이력 저장 / 쿨다운 해제의 단위. 개별 알림이면 자기 자신 하나.
     */
    public List<AlertMessage> members() {
        return isGroup() ? grouped : List.of(this);
    }
}

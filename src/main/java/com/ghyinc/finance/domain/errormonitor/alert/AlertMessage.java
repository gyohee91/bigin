package com.ghyinc.finance.domain.errormonitor.alert;

import com.ghyinc.finance.domain.errormonitor.detector.DetectionResult;
import com.ghyinc.finance.domain.errormonitor.dto.ErrorEventCommand;
import lombok.Builder;

import java.time.Instant;

@Builder
public record AlertMessage(
        DetectionResult detection,
        int windowSeconds,
        Instant occurredAt,     // 임계값을 넘긴 이벤트의 발생 시각 → 감지 지연 측정 기준
        String requestId,
        String sampleMessage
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

    public String errorType() {
        return detection.errorType();
    }
}

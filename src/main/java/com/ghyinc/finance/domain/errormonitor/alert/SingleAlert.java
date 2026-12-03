package com.ghyinc.finance.domain.errormonitor.alert;

import com.ghyinc.finance.domain.errormonitor.detector.DetectionResult;
import lombok.Builder;

import java.time.Instant;
import java.util.List;

@Builder
public record SingleAlert(
        DetectionResult detection,
        int windowSeconds,
        Instant occurredAt,
        String requestId,
        String sampleMessage
) implements AlertMessage {
    @Override
    public List<SingleAlert> members() {
        return List.of(this);
    }

    @Override
    public List<DetectionResult> releasableDetections() {
        return List.of(detection);
    }
}

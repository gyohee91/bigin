package com.ghyinc.finance.domain.errormonitor.detector;

import java.time.Instant;

public interface ErrorSpikeDetector {
    DetectionResult detect(String errorType, Instant occurredAt);

    void releaseCooldown(String errorType, String cooldownToken);
}

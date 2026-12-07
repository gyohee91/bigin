package com.ghyinc.finance.domain.errormonitor.detector;

import com.ghyinc.finance.domain.errormonitor.enums.DetectedBy;
import com.ghyinc.finance.domain.errormonitor.support.ErrorType;

import java.time.Instant;

public interface ErrorSpikeDetector {
    /** 이 감지기가 만드는 DetectionResult의 DetectedBy 값. 쿨다운 해제 때 결과로부터 감지기를 찾는 키다. */
    DetectedBy detectedBy();

    DetectionResult detect(ErrorType errorType, Instant occurredAt);

    void releaseCooldown(ErrorType errorType, String cooldownToken);
}

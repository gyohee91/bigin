package com.ghyinc.finance.domain.errormonitor.detector;

import com.ghyinc.finance.domain.errormonitor.enums.DetectedBy;
import com.ghyinc.finance.domain.errormonitor.support.ErrorType;

public record DetectionResult(
        Decision decision,
        ErrorType errorType,
        long estimatedCount,
        long threshold,
        DetectedBy detectedBy,
        String cooldownToken        // FIRED일 때만 존재 - 발송 최초 실패 시 본인이 잡은 cooldown만 해제하기 위함
) {
    public enum Decision {
        NORMAL, FIRED, SUPPRESSED
    }

    public static DetectionResult normal(ErrorType errorType) {
        return new DetectionResult(Decision.NORMAL, errorType, 0, 0, null, null);
    }

    public boolean fired() {
        return decision == Decision.FIRED;
    }

    public boolean suppressed() {
        return decision == Decision.SUPPRESSED;
    }
}

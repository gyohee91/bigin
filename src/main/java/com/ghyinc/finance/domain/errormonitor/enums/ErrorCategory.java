package com.ghyinc.finance.domain.errormonitor.enums;

import com.ghyinc.finance.global.metrics.MetricTag;

import java.util.Objects;

/**
 * ErrorType가 만드는 errorType 접두사. 지표 태그의 카디널리티를 이 집합으로 제한한다.
 */
public enum ErrorCategory implements MetricTag {
    HTTP_5XX, CB_OPEN, RETRY_EXHAUSTED, DLQ, CLIENT, JOB_FAILED, BIZ_FAILED,
    OTHER;  // 알 수 없는 값을 여기로 모은다

    public static ErrorCategory of(String category) {
        if (Objects.isNull(category))   return OTHER;
        for (ErrorCategory value : values()) {
            if (Objects.equals(value.name(), category)) return value;
        }
        return OTHER;
    }

    @Override
    public String tag() {
        return name();
    }
}

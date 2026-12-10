package com.ghyinc.finance.domain.errormonitor.enums;

import com.ghyinc.finance.global.metrics.MetricTag;

public enum ErrorSource implements MetricTag {
    HTTP, CIRCUIT_BREAKER, RETRY, DLQ, CLIENT, JOB, BUSINESS;

    @Override
    public String tag() {
        return name();
    }
}

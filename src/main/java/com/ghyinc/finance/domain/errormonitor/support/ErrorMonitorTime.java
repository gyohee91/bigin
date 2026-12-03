package com.ghyinc.finance.domain.errormonitor.support;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * errormonitor 가 시각을 표시/저장/조회할때 쓰는 단일 기준 존
 */
public class ErrorMonitorTime {
    public static final String ZONE_ID = "Asia/Seoul";
    public static final ZoneId ZONE = ZoneId.of(ZONE_ID);

    private ErrorMonitorTime() {
    }

    public static LocalDateTime toLocal(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZONE);
    }
}

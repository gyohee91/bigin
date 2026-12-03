package com.ghyinc.finance.domain.errormonitor.dto;

import java.time.LocalDateTime;

/**
 * errorType x 분 단위 집계 1행. ErrorEventRepository의 집계 쿼리가 채운다.
 * 타입은 HQL이 정하는 결과 타입(year/month/... = Integer, count = Long)과 일치시켜 둔다.
 */
public record ErrorMinuteCount(
        String errorType,
        Integer year,
        Integer month,
        Integer day,
        Integer hour,
        Integer minute,
        Long count
) {
    /** 이 집계 행이 가리키는 분의 시작 시간 */
    public LocalDateTime minuteStart() {
        return LocalDateTime.of(year, month, day, hour, minute);
    }
}

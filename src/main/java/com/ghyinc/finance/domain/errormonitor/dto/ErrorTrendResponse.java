package com.ghyinc.finance.domain.errormonitor.dto;

import lombok.Builder;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 에러 추이 응답
 *
 * @param from  정규화된 조회 시작 (분 내림)
 * @param to    정규화된 조회 끝 (분 올림, 미포함)
 * @param bucketSeconds 버킷 크기 (초)
 * @param totalCount    구간 내 전체 에러 건수 (top으로 잘린 시리즈 포함)
 * @param seriesCount   구간 내 errorType 종류 수 (top으로 잘리기 전)
 * @param series        건수 상위 top개 errorType의 버킷별 건수 (빈 버킷은 0)
 */
@Builder
public record ErrorTrendResponse(
        LocalDateTime from,
        LocalDateTime to,
        int bucketSeconds,
        long totalCount,
        int seriesCount,
        List<Series> series
) {
    public record Series(String errorType, long total, List<Point> points) {}

    public record Point(LocalDateTime bucketStart, long count) {}
}

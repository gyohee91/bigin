package com.ghyinc.finance.domain.errormonitor.service;

import com.ghyinc.finance.domain.errormonitor.dto.ErrorTrendResponse;
import com.ghyinc.finance.domain.errormonitor.dto.ErrorTrendResponse.Series;
import com.ghyinc.finance.domain.errormonitor.dto.ErrorTrendResponse.Point;
import com.ghyinc.finance.domain.errormonitor.repository.ErrorEventRepository;
import com.ghyinc.finance.global.exception.ErrorTrendRequestException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * 에러 추이 조회(GET /errors/trend)
 *
 * <p>DB에서 errorType x 분 단위로 집계한 뒤 bucketSeconds로 롤업한다.
 * 한 번의 쿼리가 읽는 행 수가 (errorType 수 x 분 수) 로 제한되도록 구간(24h)과 버킷 수(1440)에 상한을 둔다</p>
 */
@Service
@RequiredArgsConstructor
public class ErrorTrendService {
    private final ErrorEventRepository errorEventRepository;

    private final Duration MAX_RANGE = Duration.ofHours(24);
    private static final int MIN_BUCKET_SECONDS = 60;
    private static final int MAX_BUCKET_SECONDS = 3600;
    private static final int MAX_BUCKETS = 1440;

    @Transactional(readOnly = true)
    public ErrorTrendResponse getTrend(LocalDateTime from, LocalDateTime to, int bucketSeconds,
                                       String errorType, int top) {
        // 분 단위 정규화: from 내림, to 올림 (집계 단위가 분이므로)
        LocalDateTime fromN = from.truncatedTo(ChronoUnit.MINUTES);
        LocalDateTime toN = to.truncatedTo(ChronoUnit.MINUTES);
        if (to.isAfter(toN))    toN = toN.plusMinutes(1);

        validate(fromN, toN, bucketSeconds);

        int bucketMinutes = bucketSeconds / 60;
        long rangeMinutes = ChronoUnit.MINUTES.between(fromN, toN);
        int bucketCount = (int) ((rangeMinutes + bucketMinutes - 1) / bucketMinutes);

        List<Object[]> rows = (Objects.isNull(errorType))
                ? errorEventRepository.aggregatePerMinute(fromN, toN)
                : errorEventRepository.aggregatePerMinuteByType(errorType, fromN, toN);

        Map<String, long[]> countsByType = new HashMap<>();
        for (Object[] row : rows) {
            String type = String.valueOf(row[0]);
            LocalDateTime minute = LocalDateTime.of(
                    ((Number) row[1]).intValue(), ((Number) row[2]).intValue(), ((Number) row[3]).intValue(),
                    ((Number) row[4]).intValue(), ((Number) row[5]).intValue());
            long count = ((Number) row[6]).longValue();

            long index = ChronoUnit.MINUTES.between(fromN, minute) / bucketMinutes;
            if (index < 0 || index >= bucketCount) {
                continue;   // 정규화 구간 밖 (방어)
            }
            countsByType.computeIfAbsent(type, k -> new long[bucketCount])[(int) index] += count;
        }

        long totalCount = 0;
        List<Map.Entry<String, long[]>> entries = new ArrayList<>(countsByType.entrySet());
        for (Map.Entry<String, long[]> e : entries) {
            totalCount += sum(e.getValue());
        }
        entries.sort(Comparator
                .<Map.Entry<String, long[]>>comparingLong(e -> sum(e.getValue())).reversed()
                .thenComparing(Map.Entry::getKey));

        List<Series> series = new ArrayList<>();
        for (Map.Entry<String, long[]> e : entries.stream().limit(top).toList()) {
            long[] counts = e.getValue();
            List<Point> points = new ArrayList<>(bucketCount);
            for (int i = 0; i < bucketCount; i++) {
                points.add(new Point(fromN.plusSeconds((long) i * bucketSeconds), counts[i]));
            }
            series.add(new Series(e.getKey(), sum(counts), points));
        }

        return new ErrorTrendResponse(fromN, toN, bucketSeconds, totalCount, countsByType.size(), series);
    }

    private void validate(LocalDateTime from, LocalDateTime to, int bucketSeconds) {
        if (!from.isBefore(to)) {
            throw new ErrorTrendRequestException("from 은 to 보다 앞이어야 합니다.");
        }
        if (Duration.between(from, to).compareTo(MAX_RANGE) > 0) {
            throw new ErrorTrendRequestException("조회 구간은 최대 " + MAX_RANGE.toHours() + "시간입니다.");
        }
        if (bucketSeconds < MIN_BUCKET_SECONDS || bucketSeconds > MAX_BUCKET_SECONDS) {
            throw new ErrorTrendRequestException(
                    "bucketSeconds 는 " + MIN_BUCKET_SECONDS + "~" + MAX_BUCKET_SECONDS + " 사이여야 합니다.");
        }
        if (bucketSeconds % 60 != 0) {
            throw new ErrorTrendRequestException("bucketSeconds 는 60의 배수여야 합니다.");
        }
        long rangeMinutes = ChronoUnit.MINUTES.between(from, to);
        long buckets = (rangeMinutes + bucketSeconds / 60 - 1) / (bucketSeconds / 60);
        if (buckets > MAX_BUCKETS) {
            throw new ErrorTrendRequestException("버킷 수가 " + MAX_BUCKETS + "개를 넘습니다. bucketSeconds 를 늘려 주세요.");
        }
    }

    private static long sum(long[] counts) {
        long s = 0;
        for (long c : counts)   s += c;
        return s;
    }
}

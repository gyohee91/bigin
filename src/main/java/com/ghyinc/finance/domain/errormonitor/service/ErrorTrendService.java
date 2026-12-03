package com.ghyinc.finance.domain.errormonitor.service;

import com.ghyinc.finance.domain.errormonitor.dto.ErrorMinuteCount;
import com.ghyinc.finance.domain.errormonitor.dto.ErrorTrendResponse;
import com.ghyinc.finance.domain.errormonitor.dto.ErrorTrendResponse.Series;
import com.ghyinc.finance.domain.errormonitor.dto.ErrorTrendResponse.Point;
import com.ghyinc.finance.domain.errormonitor.repository.ErrorEventRepository;
import com.ghyinc.finance.global.exception.ErrorTrendRequestException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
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
    private final Clock clock;

    private static final Duration DEFAULT_RANGE = Duration.ofHours(1);
    private static final Duration MAX_RANGE = Duration.ofHours(24);
    private static final int MIN_BUCKET_SECONDS = 60;
    private static final int MAX_BUCKET_SECONDS = 3600;
    private static final int MAX_BUCKETS = 1440;

    /**
     *
     * @param from      null 이면 (to - DEFAULT_RANGE)
     * @param to        null 이면 현재 (미포함)
     * @param errorType null 이거나 공백이면 전체 errorType
     */
    @Transactional(readOnly = true)
    public ErrorTrendResponse getTrend(LocalDateTime from, LocalDateTime to,
                                       int bucketSeconds,
                                       String errorType, int top) {
        LocalDateTime resolvedTo = (to != null) ? to : LocalDateTime.now(clock);
        LocalDateTime resolvedFrom = (from != null) ? from : resolvedTo.minus(DEFAULT_RANGE);

        Window window = Window.of(resolvedFrom, resolvedTo, bucketSeconds);
        List<ErrorMinuteCount> rows = fetch(window, errorType);
        List<TypeCounts> ranked = bucketize(rows, window);

        return toResponse(window, ranked, top);
    }

    private List<ErrorMinuteCount> fetch(Window window, String errorType) {
        return (errorType == null || errorType.isBlank())
                ? errorEventRepository.aggregatePerMinute(window.from(), window.to())
                : errorEventRepository.aggregatePerMinuteByType(errorType, window.from(), window.to());
    }

    /**
     * 분 단위 집계를 버킷으로 롤업하고, 건수 내림차순(동률이면 errorType 오름차순)으로 정렬해 돌려준다.
     */
    private static List<TypeCounts> bucketize(List<ErrorMinuteCount> rows, Window window) {
        Map<String, long[]> countsByType = new HashMap<>();
        for (ErrorMinuteCount row : rows) {
            long index = window.indexOf(row.minuteStart());
            if (index < 0) {
                continue;   // 정규화 구간 밖 (방어)
            }
            countsByType.computeIfAbsent(row.errorType(), k -> new long[window.bucketCount()])[(int) index] += row.count();
        }
        return countsByType.entrySet().stream()
                .map(e -> new TypeCounts(e.getKey(), e.getValue(), Arrays.stream(e.getValue()).sum()))
                .sorted(Comparator.comparing(TypeCounts::total).reversed().thenComparing(TypeCounts::errorType))
                .toList();
    }

    private static ErrorTrendResponse toResponse(Window window, List<TypeCounts> ranked, int top) {
        long totalCount = ranked.stream().mapToLong(TypeCounts::total).sum();
        List<Series> series = ranked.stream().limit(top)
                .map(typeCounts -> toSeries(window, typeCounts))
                .toList();
        return new ErrorTrendResponse(window.from(), window.to(), window.bucketSeconds(),
                totalCount, ranked.size(), series);
    }

    private static Series toSeries(Window window, TypeCounts typeCounts) {
        List<Point> points = new ArrayList<>(window.bucketCount());
        for (int i = 0; i < window.bucketCount(); i++) {
            points.add(new Point(window.from().plusSeconds((long) i * window.bucketSeconds()), typeCounts.counts()[i]));
        }
        return new Series(typeCounts.errorType(), typeCounts.total(), points);
    }

    private record TypeCounts(String errorType, long[] counts, long total) {}

    /**
     * 분 단위로 정규화한 조회 구간과 버킷 구성. 만들어지는 순간 검증도 끝난다.
     */
    private record Window(
            LocalDateTime from, LocalDateTime to,
            int bucketSeconds, int bucketMinutes, int bucketCount
    ) {
        static Window of(LocalDateTime from, LocalDateTime to, int bucketSeconds) {
            // 분 단위 정규화: from 내림, to 올림 (집계 단위가 분이므로)
            LocalDateTime fromN = from.truncatedTo(ChronoUnit.MINUTES);
            LocalDateTime toN = to.truncatedTo(ChronoUnit.MINUTES);
            if (to.isAfter(toN))    toN = toN.plusMinutes(1);

            if (!fromN.isBefore(toN)) {
                throw new ErrorTrendRequestException("from 은 to 보다 앞이어야 합니다.");
            }
            if (Duration.between(fromN, toN).compareTo(MAX_RANGE) > 0) {
                throw new ErrorTrendRequestException("조회 구간은 최대 " + MAX_RANGE.toHours() + "시간입니다.");
            }
            if (bucketSeconds < MIN_BUCKET_SECONDS || bucketSeconds > MAX_BUCKET_SECONDS) {
                throw new ErrorTrendRequestException(
                        "bucketSeconds 는 " + MIN_BUCKET_SECONDS + "~" + MAX_BUCKET_SECONDS + " 사이여야 합니다.");
            }
            if (bucketSeconds % 60 != 0) {
                throw new ErrorTrendRequestException("bucketSeconds 는 60의 배수여야 합니다.");
            }

            int bucketMinutes = bucketSeconds / 60;
            long rangeMinutes = ChronoUnit.MINUTES.between(fromN, toN);
            long buckets = (rangeMinutes + bucketMinutes - 1) / bucketMinutes;
            if (buckets > MAX_BUCKETS) {
                throw new ErrorTrendRequestException("버킷 수가 " + MAX_BUCKETS + "개를 넘습니다. bucketSeconds 를 늘려 주세요.");
            }
            return new Window(fromN, toN, bucketSeconds, bucketMinutes, (int) buckets);
        }

        /**
         * 해당 분이 속한 버킷 번호. 구간 밖이면 -1
         */
        int indexOf(LocalDateTime minute) {
            long minutes = ChronoUnit.MINUTES.between(from, minute);
            if (minutes < 0)    return -1;
            long index = minutes / bucketMinutes;
            return index >= bucketCount ? -1 : (int) index;
        }
    }
}

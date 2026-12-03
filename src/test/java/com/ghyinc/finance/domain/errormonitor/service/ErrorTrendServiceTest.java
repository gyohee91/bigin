package com.ghyinc.finance.domain.errormonitor.service;

import com.ghyinc.finance.domain.errormonitor.dto.ErrorMinuteCount;
import com.ghyinc.finance.domain.errormonitor.dto.ErrorTrendResponse;
import com.ghyinc.finance.domain.errormonitor.repository.ErrorEventRepository;
import com.ghyinc.finance.domain.errormonitor.support.ErrorMonitorTime;
import com.ghyinc.finance.global.exception.ErrorTrendRequestException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ErrorTrendServiceTest {
    static final LocalDateTime FROM = LocalDateTime.of(2026,12,1,10,0);
    static final LocalDateTime TO = LocalDateTime.of(2026,12,1,11,0);
    static final String TYPE_A = "HTTP_5XX:NullPointerException";
    static final String TYPE_B = "CB_OPEN:KAKAO_BANK";
    static final Instant NOW = Instant.parse("2026-12-01T02:00:30Z");

    @Mock
    ErrorEventRepository repository;

    ErrorTrendService service;

    @BeforeEach
    void setUp() {
        service = new ErrorTrendService(repository, Clock.fixed(NOW, ErrorMonitorTime.ZONE));
    }

    /** [errorType, y, m, d, h, mi, count] */
    private static ErrorMinuteCount row(String type, int hour, int minute, long count) {
        return new ErrorMinuteCount(type, 2026, 12, 1, hour, minute, count);
    }

    private void givenRows(ErrorMinuteCount... rows) {
        when(repository.aggregatePerMinute(any(), any())).thenReturn(new ArrayList<>(List.of(rows)));
    }

    @Nested
    @DisplayName("집계")
    class Aggregate {
        @Test
        @DisplayName("1분 버킷: 구간 내 모든 버킷을 0으로 채워 반환한다")
        void zeroFilled() {
            givenRows(row(TYPE_A, 10, 5, 3), row(TYPE_A, 10, 7, 2));

            ErrorTrendResponse r = service.getTrend(FROM, TO, 60, null, 10);

            assertThat(r.series()).hasSize(1);
            var points = r.series().get(0).points();
            assertThat(points).hasSize(60);
            assertThat(points.get(0).bucketStart()).isEqualTo(FROM);
            assertThat(points.get(5).count()).isEqualTo(3);
            assertThat(points.get(6).count()).isZero();
            assertThat(points.get(7).count()).isEqualTo(2);
            assertThat(points.get(59).bucketStart()).isEqualTo(FROM.plusMinutes(59));
        }

        @Test
        @DisplayName("5분 버킷: 분 단위 행을 버킷으로 합산한다")
        void rollup() {
            givenRows(row(TYPE_A, 10, 0, 1), row(TYPE_A, 10, 4, 2), row(TYPE_A, 10, 5, 4));

            ErrorTrendResponse r = service.getTrend(FROM, TO, 300, null, 10);

            var points = r.series().get(0).points();
            assertThat(points).hasSize(12);
            assertThat(points.get(0).count()).isEqualTo(3);     // 10:00~10:04
            assertThat(points.get(1).count()).isEqualTo(4);     // 10:05~10:09
            assertThat(points.get(1).bucketStart()).isEqualTo(FROM.plusMinutes(5));
            assertThat(r.series().get(0).total()).isEqualTo(7);
        }

        @Test
        @DisplayName("구간 끝이 버킷 크기로 나누어 떨어지지 않으면 마지막 버킷을 올림한다")
        void lastPartialBucket() {
            givenRows(row(TYPE_A, 10, 10, 1));

            ErrorTrendResponse r = service.getTrend(FROM, FROM.plusMinutes(11), 300, null, 10);

            assertThat(r.series().get(0).points()).hasSize(3);  // 0~5, 5~10, 10~11
            assertThat(r.series().get(0).points().get(2).count()).isEqualTo(1);
        }

        @Test
        @DisplayName("구간 밖 행은 무시한다")
        void ignoresOutOfRange() {
            givenRows(row(TYPE_A, 9, 59, 5), row(TYPE_A, 11, 0, 5), row(TYPE_A, 10, 30, 2));

            ErrorTrendResponse r = service.getTrend(FROM, TO, 60, null, 10);

            assertThat(r.totalCount()).isEqualTo(2);
        }

        @Test
        @DisplayName("결과가 없으면 빈 series, 합계 0")
        void empty() {
            givenRows();

            ErrorTrendResponse r = service.getTrend(FROM, TO, 60, null, 10);

            assertThat(r.series()).isEmpty();
            assertThat(r.totalCount()).isZero();
            assertThat(r.seriesCount()).isZero();
        }

        @Test
        @DisplayName("from 직전 분의 집계는 버킷 0 에 섞이지 않는다")
        void minuteBeforeFrom_isExcluded() {
            givenRows(row(TYPE_A, 9, 59, 3));

            ErrorTrendResponse r = service.getTrend(FROM, TO, 300, null, 10);

            assertThat(r.totalCount()).isZero();
            assertThat(r.series()).isEmpty();
        }
    }

    @Nested
    @DisplayName("시리즈 정렬 / top")
    class Series {
        @Test
        @DisplayName("건수 내림차순으로 정렬하고 top 개로 자르되, totalCount/seriesCount 는 자르기 전 기준이다")
        void topLimit() {
            givenRows(row(TYPE_A, 10, 1, 10), row(TYPE_B, 10, 1, 3), row("DLQ:X", 10, 1, 7));

            ErrorTrendResponse r = service.getTrend(FROM, TO, 60, null, 2);

            assertThat(r.series()).extracting(ErrorTrendResponse.Series::errorType)
                    .containsExactly(TYPE_A, "DLQ:X");
            assertThat(r.totalCount()).isEqualTo(20);
            assertThat(r.seriesCount()).isEqualTo(3);
        }

        @Test
        @DisplayName("건수가 같으면 errorType 오름차순")
        void tieBreak() {
            givenRows(row("B", 10, 1, 1), row("A", 10, 1, 1));

            ErrorTrendResponse r = service.getTrend(FROM, TO, 60, null, 10);

            assertThat(r.series()).extracting(ErrorTrendResponse.Series::errorType).containsExactly("A", "B");
        }
    }

    @Nested
    @DisplayName("정규화 / 필터")
    class Normalization {
        @Test
        @DisplayName("from 은 분 내림, to 는 분 올림한다")
        void normalizesToMinutes() {
            givenRows();

            ErrorTrendResponse r = service.getTrend(
                    LocalDateTime.of(2026, 12, 1, 10, 0, 30),
                    LocalDateTime.of(2026, 12, 1, 10, 5, 1), 60, null, 10);

            assertThat(r.from()).isEqualTo(LocalDateTime.of(2026, 12, 1, 10, 0));
            assertThat(r.to()).isEqualTo(LocalDateTime.of(2026, 12, 1, 10, 6));
        }

        @Test
        @DisplayName("errorType 이 있으면 타입 필터 쿼리를 쓴다")
        void usesTypeQuery() {
            when(repository.aggregatePerMinuteByType(any(), any(), any())).thenReturn(List.of(row(TYPE_A, 10, 1, 1)));

            service.getTrend(FROM, TO, 60, TYPE_A, 10);

            verify(repository).aggregatePerMinuteByType(TYPE_A, FROM, TO);
        }

        @Test
        @DisplayName("from/to 가 없으면 최근 1시간으로 조회한다")
        void defaultsToLastHour() {
            ErrorTrendResponse r = service.getTrend(null, null, 60, null, 10);

            assertThat(r.from()).isEqualTo(LocalDateTime.of(2026, 12, 1, 10, 0));
            assertThat(r.to()).isEqualTo(LocalDateTime.of(2026, 12, 1, 11, 1));   // 11:00:30 을 분 올림
        }

        @Test
        @DisplayName("공백 errorType 은 전체 조회로 취급한다")
        void blankErrorType_isAll() {
            service.getTrend(FROM, TO, 60, "  ", 10);

            verify(repository).aggregatePerMinute(FROM, TO);
            verify(repository, never()).aggregatePerMinuteByType(any(), any(), any());
        }
    }

    @Nested
    @DisplayName("입력 검증")
    class Validation {
        @Test
        @DisplayName("from >= to 는 거부")
        void fromNotBeforeTo() {
            assertThatThrownBy(() -> service.getTrend(TO, FROM, 60, null, 10))
                    .isInstanceOf(ErrorTrendRequestException.class);
            assertThatThrownBy(() -> service.getTrend(FROM, FROM, 60, null, 10))
                    .isInstanceOf(ErrorTrendRequestException.class);
            verifyNoInteractions(repository);
        }

        @Test
        @DisplayName("24시간 초과 구간은 거부, 정확히 24시간은 허용")
        void maxRange() {
            assertThatThrownBy(() -> service.getTrend(FROM, FROM.plusHours(24).plusMinutes(1), 3600, null, 10))
                    .isInstanceOf(ErrorTrendRequestException.class)
                    .hasMessageContaining("24");

            givenRows();
            assertThat(service.getTrend(FROM, FROM.plusHours(24), 60, null, 10).series()).isEmpty();
        }

        @Test
        @DisplayName("bucketSeconds 가 60의 배수가 아니거나 범위 밖이면 거부")
        void bucketSeconds() {
            assertThatThrownBy(() -> service.getTrend(FROM, TO, 90, null, 10))
                    .isInstanceOf(ErrorTrendRequestException.class);
            assertThatThrownBy(() -> service.getTrend(FROM, TO, 30, null, 10))
                    .isInstanceOf(ErrorTrendRequestException.class);
            assertThatThrownBy(() -> service.getTrend(FROM, TO, 3660, null, 10))
                    .isInstanceOf(ErrorTrendRequestException.class);
        }
    }
}
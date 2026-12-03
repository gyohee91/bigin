package com.ghyinc.finance.domain.errormonitor.metrics;

import com.ghyinc.finance.domain.errormonitor.enums.ErrorCategory;
import com.ghyinc.finance.domain.errormonitor.enums.ErrorSource;
import com.ghyinc.finance.domain.errormonitor.support.ErrorType;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class ErrorMonitorMetricsTest {
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    ErrorMonitorMetrics metrics;

    @BeforeEach
    void setUp() {
        metrics = new ErrorMonitorMetrics(registry);
    }

    private double alerts(String result, String category) {
        return registry.get("error_monitor.alerts")
                .tag("result", result)
                .tag("category", category)
                .counter().count();
    }

    @Test
    @DisplayName("source/result x category 시계열이 기록 전부터 0 으로 등록된다")
    void preRegistersAllSeries() {
        for (ErrorSource source : ErrorSource.values()) {
            assertThat(registry.get("error_monitor.events.received").tag("source", source.name()).counter().count()).isZero();
        }
        for (String result : List.of("suppressed", "sent", "failed")) {
            for (ErrorCategory category : ErrorCategory.values()) {
                assertThat(this.alerts(result, category.name())).isZero();
            }
        }
    }

    @Test
    @DisplayName("received 는 source 별로 증가한다 (increment 누락 회귀 방지)")
    void received_increments() {
        metrics.received(ErrorSource.HTTP);
        metrics.received(ErrorSource.HTTP);
        metrics.received(ErrorSource.DLQ);

        assertThat(registry.get("error_monitor.events.received").tag("source", "HTTP").counter().count()).isEqualTo(2.0);
        assertThat(registry.get("error_monitor.events.received").tag("source", "DLQ").counter().count()).isEqualTo(1.0);
    }

    @Test
    @DisplayName("alertSent 는 sent 카운터를 올리고 감지 지연을 기록한다")
    void alertSent_countsAndRecordsLatency() {
        metrics.alertSent("HTTP_5XX", Duration.ofSeconds(3));

        assertThat(this.alerts("sent", "HTTP_5XX")).isEqualTo(1.0);
        assertThat(registry.get("error_monitor.detection.latency").timer().count()).isEqualTo(1L);
        assertThat(registry.get("error_monitor.detection.latency").timer().totalTime(TimeUnit.SECONDS)).isEqualTo(3.0);
    }

    @Test
    @DisplayName("suppressed / failed 는 각자의 result 로만 센다")
    void suppressedAndFailed_areCountedSeparately() {
        metrics.suppressed("CB_OPEN");
        metrics.alertFailed("CB_OPEN");
        metrics.alertFailed("CB_OPEN");

        assertThat(this.alerts("suppressed", "CB_OPEN")).isEqualTo(1.0);
        assertThat(this.alerts("failed", "CB_OPEN")).isEqualTo(2.0);
        assertThat(this.alerts("sent", "CB_OPEN")).isZero();
    }

    @Test
    @DisplayName("알 수 없는 카테고리는 OTHER 로 모은다 (카디널리티 제한)")
    void unknownCategory_goesToOther() {
        metrics.suppressed("SOMETHING_NEW");
        metrics.suppressed(null);

        assertThat(this.alerts("suppressed", "OTHER")).isEqualTo(2.0);
    }

    @Test
    @DisplayName("dropped / fallback 카운터")
    void droppedAndFallback() {
        metrics.dropped();
        metrics.fallback();
        metrics.fallback();

        assertThat(registry.get("error_monitor.events.dropped").counter().count()).isEqualTo(1.0);
        assertThat(registry.get("error_monitor.events.fallback").counter().count()).isEqualTo(2.0);
    }

    @Test
    @DisplayName("ErrorType 가 만드는 모든 카테고리는 ErrorCategory 에 있다 (OTHER 로 새지 않는다)")
    void errorTypesCategories_areAllMapped() {
        List<ErrorType> errorTypes = List.of(
                ErrorType.serverError(new RuntimeException("x")),
                ErrorType.circuitOpen("kakaoBank"),
                ErrorType.retryExhausted("partnerRetry"),
                ErrorType.dlq("loan-limit-completed"),
                ErrorType.client("E001"));

        for (ErrorType errorType : errorTypes) {
            assertThat(errorType.errorCategory())
                    .as(errorType.value())
                    .isNotEqualTo(ErrorCategory.OTHER);
        }
    }

    @Test
    @DisplayName("detectionFailed 는 category 별로 세고, 기록 전부터 0 으로 등록된다")
    void detectionFailed_counts() {
        for (ErrorCategory category : ErrorCategory.values()) {
            assertThat(registry.get("error_monitor.detection.failed").tag("category", category.name()).counter().count())
                    .isZero();
        }

        metrics.detectionFailed("HTTP_5XX");
        metrics.detectionFailed("HTTP_5XX");
        metrics.detectionFailed("SOMETHING_NEW");     // 알 수 없는 카테고리는 OTHER

        assertThat(registry.get("error_monitor.detection.failed").tag("category", "HTTP_5XX").counter().count())
                .isEqualTo(2.0);
        assertThat(registry.get("error_monitor.detection.failed").tag("category", "OTHER").counter().count())
                .isEqualTo(1.0);
    }
}
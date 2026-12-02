package com.ghyinc.finance.domain.errormonitor.metrics;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ErrorMonitorRetentionMetricsTest {

    @Test
    @DisplayName("sampled_out과 테이블별 retention.deleted 카운터가 올라간다")
    void counters() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ErrorMonitorMetrics metrics = new ErrorMonitorMetrics(registry);

        metrics.persistSampledOut();
        metrics.persistSampledOut();
        metrics.retentionDeleted("event", 500);
        metrics.retentionDeleted("alert_history", 7);

        assertThat(registry.get("error_monitor.persist.sampled_out").counter().count()).isEqualTo(2.0);
        assertThat(registry.get("error_monitor.retention.deleted").tag("table", "event").counter().count())
                .isEqualTo(500.0);
        assertThat(registry.get("error_monitor.retention.deleted").tag("table", "alert_history").counter().count())
                .isEqualTo(7.0);
    }
}
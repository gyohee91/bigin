package com.ghyinc.finance.domain.errormonitor.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ErrorMonitorGroupedMetricsTest {

    @Test
    @DisplayName("grouped()는 result=grouped 카운터를 올린다")
    void groupedCounter() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ErrorMonitorMetrics metrics = new ErrorMonitorMetrics(registry);

        metrics.grouped("CB_OPEN");
        metrics.grouped("CB_OPEN");

        double total = registry.find("error_monitor.alerts").tag("result", "grouped")
                .counters().stream().mapToDouble(Counter::count).sum();
        assertThat(total).isEqualTo(2.0);
    }
}
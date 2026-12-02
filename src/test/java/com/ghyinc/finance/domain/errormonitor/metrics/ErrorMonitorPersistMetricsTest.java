package com.ghyinc.finance.domain.errormonitor.metrics;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.concurrent.LinkedBlockingQueue;

import static org.assertj.core.api.Assertions.assertThat;

class ErrorMonitorPersistMetricsTest {

    @Test
    @DisplayName("persist.dropped / persist.failed 카운터와 큐 깊이 게이지가 올라간다")
    void persistMetrics() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ErrorMonitorMetrics metrics = new ErrorMonitorMetrics(registry);
        LinkedBlockingQueue<String> queue = new LinkedBlockingQueue<>();
        metrics.bindPersistQueue(queue);

        metrics.persistDropped();
        metrics.persistFailed(3);
        queue.add("a");
        queue.add("b");

        assertThat(registry.get("error_monitor.persist.dropped").counter().count()).isEqualTo(1.0);
        assertThat(registry.get("error_monitor.persist.failed").counter().count()).isEqualTo(3.0);
        assertThat(registry.get("error_monitor.persist.queue.size").gauge().value()).isEqualTo(2.0);
    }
}
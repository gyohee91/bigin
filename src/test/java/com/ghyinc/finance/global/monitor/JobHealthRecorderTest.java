package com.ghyinc.finance.global.monitor;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class JobHealthRecorderTest {

    @Test
    @DisplayName("성공 시각을 작업별 게이지로 남긴다")
    void recordSuccess() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        Clock clock = Clock.fixed(Instant.parse("2026-12-09T00:00:00Z"), ZoneOffset.UTC);

        new JobHealthRecorder(registry, clock).recordSuccess("A.run");

        assertThat(registry.get("job.last.success.timestamp").tag("job", "A.run").gauge().value())
                .isEqualTo(Instant.parse("2026-12-09T00:00:00Z").getEpochSecond());
    }
}
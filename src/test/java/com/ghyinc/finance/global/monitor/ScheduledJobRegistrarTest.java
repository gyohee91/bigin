package com.ghyinc.finance.global.monitor;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class ScheduledJobRegistrarTest {

    @Test
    @DisplayName("등록된 @Scheduled 작업마다 기동 시각으로 게이지를 만든다")
    void registerAll() throws NoSuchMethodException {
        Instant started = Instant.parse("2026-12-10T00:00:00Z");
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        JobHealthRecorder recorder = new JobHealthRecorder(registry, Clock.fixed(started, ZoneOffset.UTC));

        try(AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(Sample.class)) {
            new ScheduledJobRegistrar(context, recorder).registerAll();
        }

        assertThat(registry.get("job.last.success.timestamp").tag("job", "Sample.tick").gauge().value())
                .isEqualTo(started.getEpochSecond());
        assertThat(registry.find("job.last.success.timestamp").tag("job", "Sample.plain").gauge()).isNull();
    }

    public static class Sample {
        @Scheduled(fixedDelay = 1000)
        public void tick() {
        }

        public void plain() {
        }
    }
}
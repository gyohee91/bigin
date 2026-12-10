package com.ghyinc.finance.global.monitor;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.Clock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class ScheduledJobMonitorAspectTest {
    private final ErrorReporter reporter = mock(ErrorReporter.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final JobHealthRecorder health = new JobHealthRecorder(registry, Clock.systemUTC());
    private Job proxy;

    @BeforeEach
    void setUp() {
        AspectJProxyFactory factory = new AspectJProxyFactory(new Target());
        factory.addAspect(new ScheduledJobMonitorAspect(reporter, health));
        proxy = factory.getProxy();
    }

    @Test
    @DisplayName("성공하면 마지막 성공을 남기고 실패 보고는 하지 않는다")
    void success() {
        proxy.ok();

        assertThat(registry.find("job.last.success.timestamp").tag("job", "Target.ok").gauge()).isNotNull();
        verifyNoInteractions(reporter);
    }

    @Test
    @DisplayName("실패하면 보고하고 예외를 그대로 다시 던진다")
    void failure() {
        assertThatThrownBy(() -> proxy.boom()).isInstanceOf(IllegalStateException.class);

        verify(reporter).recordJobFailure(eq("Target.boom"), any(IllegalStateException.class));
        assertThat(registry.find("job.last.success.timestamp").tag("job", "Target.boom").gauge()).isNull();
    }

    public interface Job {
        void ok();

        void boom();
    }

    public static class Target implements Job {

        @Override
        @Scheduled(fixedDelay = 1000)
        public void ok() {

        }

        @Override
        @Scheduled(fixedDelay = 1000)
        public void boom() {
            throw new IllegalStateException("boom");
        }
    }
}
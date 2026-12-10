package com.ghyinc.finance.global.monitor;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 작업별 마지막 성공 시각(epoch 초) 게이지. "실행되지 않는 작업"은 실패 이벤트로 잡히지 않으므로,
 * 이 값이 오래 갱신되지 않는 것을 Prometheus 경보로 잡는다. job 태그는 코드에 고정된 작업 수만큼만 생긴다.
 */
@Component
public class JobHealthRecorder {
    private final MeterRegistry registry;
    private final Clock clock;
    private final Map<String, AtomicLong> lastSuccess = new ConcurrentHashMap<>();

    public JobHealthRecorder(MeterRegistry registry, Clock clock) {
        this.registry = registry;
        this.clock = clock;
    }

    public void recordSuccess(String jobName) {
        lastSuccess.computeIfAbsent(jobName, this::register)
                .set(clock.instant().getEpochSecond());
    }

    private AtomicLong register(String jobName) {
        AtomicLong value = new AtomicLong();
        Gauge.builder("job.last.success.timestamp", value, AtomicLong::get)
                .description("작업의 마지막 성공 시각(epoch 초)")
                .baseUnit("seconds")
                .tag("job", jobName)
                .register(registry);
        return value;
    }
}

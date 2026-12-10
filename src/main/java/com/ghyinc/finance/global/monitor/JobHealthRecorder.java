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

    /**
     * 기동 시점에 게이지를 미리 만들고 값을 기동 시각으로 둔다. 한 번도 성공하지 못 한 작업도
     * "기동 후 N시간 동안 성공 없음" 으로 경보에 잡히게 하기 위해서다. 이미 성공 기록이 있으면 유지한다.
     */
    public void initialize(String jobName) {
        lastSuccess.computeIfAbsent(jobName, this::register)
                .compareAndSet(0L, clock.instant().getEpochSecond());
    }
}

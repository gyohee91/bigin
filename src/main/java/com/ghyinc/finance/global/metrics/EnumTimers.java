package com.ghyinc.finance.global.metrics;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.Timer;

import java.util.EnumMap;
import java.util.Map;

/**
 * enum 값별 타이머(p50/p95/p99)를 생성 시 한 번에 등록한다
 */
public final class EnumTimers<E extends Enum<E> & MetricTag> {
    private final MeterRegistry registry;
    private final Map<E, Timer> timers;

    public EnumTimers(Class<E> type, MeterRegistry registry, String name, String tagKey) {
        this(type, registry, name, tagKey, Tags.empty(), null);
    }

    public EnumTimers(Class<E> type, MeterRegistry registry, String name, String tagKey, Tags fixedTags, String description) {
        this.registry = registry;
        this.timers = new EnumMap<>(type);
        for (E key : type.getEnumConstants()) {
            timers.put(key, Timer.builder(name)
                            .description(description)
                            .tags(fixedTags)
                            .tag(tagKey, key.tag())
                            .publishPercentiles(0.5, 0.95, 0.99)
                    .register(registry));
        }
    }

    public Timer.Sample start() {
        return Timer.start(registry);
    }

    public void stop(Timer.Sample sample, E key) {
        sample.stop(timers.get(key));
    }
}

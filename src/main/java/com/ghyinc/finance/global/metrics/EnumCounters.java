package com.ghyinc.finance.global.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;

import java.util.EnumMap;
import java.util.Map;

/**
 * enum 값별 카운터를 생성 시 한 번에 등록한다. 기록은 enum으로만 하므로 태그 오타 없음
 */
public final class EnumCounters<E extends Enum<E> & MetricTag> {
    private final Map<E, Counter> counters;

    public EnumCounters(Class<E> type, MeterRegistry registry, String name, String tagKey) {
        this(type, registry, name, tagKey, Tags.empty(), null);
    }

    public EnumCounters(Class<E> type, MeterRegistry registry, String name, String tagKey, Tags fixedTags, String description) {
        this.counters = new EnumMap<>(type);
        for(E key : type.getEnumConstants()) {
            counters.put(key,
                    Counter.builder(name)
                            .description(description)
                            .tags(fixedTags)
                            .tag(tagKey, key.tag())
                            .register(registry));
        }
    }

    public void increment(E key) {
        counters.get(key).increment();
    }
}

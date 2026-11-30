package com.ghyinc.finance.global.metrics;

import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.config.MeterFilter;
import io.micrometer.core.instrument.config.MeterFilterReply;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Configuration
public class MetricsConventionConfig {
    /** 값이 무한히 늘어나는 식별자는 태그로 쓸 수 없다 */
    private static final Set<String> FORBIDDEN_TAG_KEYS = Set.of("inquiryNo", "userId", "loReqtNo", "requestId", "traceId");
    private final Set<String> wanted = ConcurrentHashMap.newKeySet();

    @Bean
    public MeterFilter forbiddenTagKeyGuard() {
        return new MeterFilter() {
            @Override
            public MeterFilterReply accept(Meter.Id id) {
                boolean forbidden = id.getTags().stream()
                        .anyMatch(t -> FORBIDDEN_TAG_KEYS.contains(t.getKey()));
                if (!forbidden) return MeterFilterReply.NEUTRAL;

                if (wanted.add(id.getName())) {     // 이름당 한 번만 경고
                    log.warn("[Metrics] 금지된 태그 키가 있어 지표를 기록하지 않습니다. name={} tags={}", id.getName(), id.getTags());
                }
                return MeterFilterReply.DENY;
            }
        };
    }
}

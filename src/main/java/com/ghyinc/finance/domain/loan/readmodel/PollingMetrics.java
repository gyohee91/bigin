package com.ghyinc.finance.domain.loan.readmodel;

import com.ghyinc.finance.global.metrics.EnumCounters;
import com.ghyinc.finance.global.metrics.EnumTimers;
import com.ghyinc.finance.global.metrics.MetricTag;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

/**
 * 폴링 API 매트릭 모음. 미터를 생성 시 한 번만 등록해 호출마다 빌더/조회 비용을 없애고,
 * 문자열 대신 enum으로만 기록하게 해 오타를 막는다.
 * <ul>
 *     <li>{@code polling.service{path=...}}: 응답 경로별 처리 시간</li>
 *     <li>{@code polling.readmodel{result=...}}: 결과 카운터 (hit/miss/write_* 등은 Store가 기록)</li>
 *     <li>{@code polling.readmodel.parse}: 항목 JSON 파싱 시간</li>
 * </ul>
 */
@Component
public class PollingMetrics {
    /**
     * polling.service 의 path 태그. 값은 기존 문자열과 같게 유지(대시보드 호환)
     */
    public enum Path implements MetricTag {
        DB("db"),
        REDIS("redis"),
        UNCHANGED("unchanged"),
        REBUILD("rebuild"),
        FALLBACK_DOWN("fallback_down"),
        FALLBACK_SEED("fallback_seed");

        private final String tag;

        Path(String tag) {
            this.tag = tag;
        }

        @Override
        public String tag() {
            return tag;
        }
    }

    /**
     * polling.readmodel 의 result 태그 중 서비스/어댑터가 기록하는 것
     */
    public enum Outcome implements MetricTag {
        // 읽기
        HIT("hit"),
        UNCHANGED("unchanged"),
        MISS("miss"),
        STALE("stale"),
        READ_FAIL("read_fail"),
        // 쓰기
        WRITE_OK("write_ok"),
        WRITE_FAIL("write_fail"),
        WRITE_SKIPPED_NO_META("write_skipped_no_meta"),
        WRITE_SKIPPED_DOWN("write_skipped_down"),           // Redis 구간이라 쓰기를 건너뜀(reconcile 로 복귀)
        WRITE_FAIL_SERIALIZE("write_fail_serialize"), // 직렬화/인자 조립 실패(Redis 문제는 아님 -> down 처리 안함)
        // 서비스/어댑터
        FALLBACK("fallback"),
        READ_REPAIR("read_repair"),
        PARSE_FAIL("parse_fail");

        private final String tag;

        Outcome(String tag) {
            this.tag = tag;
        }

        @Override
        public String tag() {
            return tag;
        }
    }

    /**
     * polling.readmodel.redis 의 op 태그
     */
    public enum RedisOp implements MetricTag {
        READ("read"),
        WRITE("write");

        private final String tag;

        RedisOp(String tag) {
            this.tag = tag;
        }

        @Override
        public String tag() {
            return tag;
        }
    }

    private final MeterRegistry meterRegistry;
    private final EnumTimers<Path> serviceTimers;
    private final EnumCounters<Outcome> counters;
    private final EnumTimers<RedisOp> redisOkTimers;
    private final EnumTimers<RedisOp> redisErrorTimers;
    private final Timer parseTimer;

    private static final String REDIS_DESC = "Redis 읽기모델 호출 시간 (redis.execute 구간만)";

    public PollingMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
        this.serviceTimers = new EnumTimers<>(Path.class, meterRegistry, "polling.service", "path");
        this.counters = new EnumCounters<>(Outcome.class, meterRegistry, "polling.readmodel", "result");
        this.redisOkTimers = new EnumTimers<>(RedisOp.class, meterRegistry, "polling.readmodel.redis", "op", Tags.of("outcome", "ok"), REDIS_DESC);
        this.redisErrorTimers = new EnumTimers<>(RedisOp.class, meterRegistry, "polling.readmodel.redis", "op", Tags.of("outcome", "error"), REDIS_DESC);
        this.parseTimer = Timer.builder("polling.readmodel.parse")
                .publishPercentiles(0.5, 0.95, 0.99)
                .register(meterRegistry);
    }

    public Timer.Sample start() {
        return Timer.start(meterRegistry);
    }

    public void stop(Timer.Sample sample, Path path) {
        serviceTimers.stop(sample, path);
    }

    public void count(Outcome outcome) {
        counters.increment(outcome);
    }

    public void stopRedis(Timer.Sample sample, RedisOp op, boolean ok) {
        (ok ? redisOkTimers : redisErrorTimers).stop(sample, op);
    }

    public void stopParse(Timer.Sample sample) {
        sample.stop(parseTimer);
    }
}

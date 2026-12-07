package com.ghyinc.finance.domain.errormonitor.service;

import com.ghyinc.finance.domain.errormonitor.config.ErrorMonitorProperties;
import com.ghyinc.finance.domain.errormonitor.support.ErrorType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class ErrorEventSamplerTest {
    static final ErrorType TYPE = ErrorType.of("HTTP_5XX:NullPointerException");

    /**
     * 테스트가 시간을 직접 움직이는 시계
     */
    static class MutableClock extends Clock {
        private long millis = Instant.parse("2026-12-01T00:00:10Z").toEpochMilli();

        void advanceSeconds(long seconds) {
            millis += seconds * 1_000;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(millis);
        }
    }

    ErrorMonitorProperties properties = new ErrorMonitorProperties();
    MutableClock clock = new MutableClock();
    ErrorEventSampler sampler;

    @BeforeEach
    void setUp() {
        properties.setDefaultThreshold(1);
        properties.getPersist().setSamplePerTypePerMinute(3);
        sampler = new ErrorEventSampler(properties, clock);
    }

    @Test
    @DisplayName("분당 상한까지만 저장을 허용하고 넘으면 거부한다")
    void capsPerMinute() {
        assertThat(sampler.shouldPersist(TYPE)).isTrue();
        assertThat(sampler.shouldPersist(TYPE)).isTrue();
        assertThat(sampler.shouldPersist(TYPE)).isTrue();
        assertThat(sampler.shouldPersist(TYPE)).isFalse();
        assertThat(sampler.shouldPersist(TYPE)).isFalse();
    }

    @Test
    @DisplayName("다음 분이 되면 카운트가 리셋된다")
    void resetsNextMinute() {
        for (int i = 0; i < 4; i++) sampler.shouldPersist(TYPE);
        assertThat(sampler.shouldPersist(TYPE)).isFalse();

        clock.advanceSeconds(60);

        assertThat(sampler.shouldPersist(TYPE)).isTrue();
    }

    @Test
    @DisplayName("errorType 별로 따로 센다")
    void perType() {
        for (int i = 0; i < 4; i++) sampler.shouldPersist(ErrorType.of("HTTP_5XX:A"));

        assertThat(sampler.shouldPersist(ErrorType.of("HTTP_5XX:A"))).isFalse();
        assertThat(sampler.shouldPersist(ErrorType.of("HTTP_5XX:B"))).isTrue();
    }

    @Test
    @DisplayName("상한은 해당 타입의 임계값 아래로 내려가지 않는다 (DB fallback이 임계값에 닿을 수 있어야 한다)")
    void capIsAtLeastThreshold() {
        properties.getThresholds().put("RETRY_EXHAUSTED", 20L);
        ErrorType type = ErrorType.of("RETRY_EXHAUSTED:KAKAO_BANK");

        int allowed = 0;
        for (int i = 0; i < 50; i++) {
            if (sampler.shouldPersist(type)) allowed++;
        }

        assertThat(allowed).isEqualTo(20);      // 설정 상한(3)이 아니라 임계값(20)
    }

    @Test
    @DisplayName("상한이 0 이하면 샘플링하지 않는다")
    void disabled() {
        properties.getPersist().setSamplePerTypePerMinute(0);

        for (int i = 0; i < 1_000; i++) {
            assertThat(sampler.shouldPersist(TYPE)).isTrue();
        }
    }
}
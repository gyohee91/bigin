package com.ghyinc.finance.domain.errormonitor.service;

import com.ghyinc.finance.domain.errormonitor.config.ErrorMonitorProperties;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.util.Objects;

/**
 * errorType 별 분당 이력 저장 상한
 *
 * <p>감지(Redis 카운트)는 모든 이벤트를 세므로 알림에는 영향이 없고, DB INSERT 량만 제한한다.
 * 랜덤 샘플링이 아니라 "분당 첫 N건 저장" 이라 폭주 초기 이벤트가 확실히 남고, 다른 타입이 묻히지 않는다.
 * 상한은 해당 타입의 임계값 아래로 내려가지 않는다 - DB fallback이 저장된 건수로 임계값을 판단하기 때문이다.</p>
 *
 * <p>기준 시각은 이벤트 발생 시각이 아니라 처리 시각이다 (DB 쓰기 부하를 막는 것이 목적)</p>
 */
@Component
public class ErrorEventSampler {
    private final ErrorMonitorProperties properties;
    private final Clock clock;
    private final Cache<String, Window> windows = Caffeine.newBuilder()
            .maximumSize(10_000)
            .expireAfterAccess(Duration.ofMinutes(2))
            .build();

    private static final class Window {
        long minute = -1;
        long count;
    }

    @Autowired
    public ErrorEventSampler(ErrorMonitorProperties properties) {
        this(properties, Clock.systemUTC());
    }

    /** 테스트에서 시계를 교체하기 위한 생성자 */
    public ErrorEventSampler(ErrorMonitorProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * 이 이벤트의 이력을 저장해도 되는지. 상한을 넘으면 false
     */
    public boolean shouldPersist(String errorType) {
        int configured = properties.getPersist().getSamplePerTypePerMinute();
        if (configured <= 0) {
            return true;
        }
        long cap = Math.max(configured, properties.thresholdOf(errorType));
        long minute = clock.millis() / 60_000;

        Window window = windows.get(errorType, k -> new Window());
        synchronized (Objects.requireNonNull(window)) {
            if (window.minute != minute) {
                window.minute = minute;
                window.count = 0;
            }
            window.count++;
            return window.count <= cap;
        }
    }
}

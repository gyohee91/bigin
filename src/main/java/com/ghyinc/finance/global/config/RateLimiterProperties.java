package com.ghyinc.finance.global.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.List;

@ConfigurationProperties(prefix = "app.rate-limit")
public record RateLimiterProperties(Ip ip, List<Rule> user) {
    public RateLimiterProperties {
        // 값이 없으면 현재 운영 값(초당 20건)과 같은 기본값을 쓴다. 측정 전 임시값
        if (ip == null) ip = new Ip(true, "/api/**", 20, Duration.ofSeconds(1));
        user = user == null ? List.of() : List.copyOf(user);
    }

    /**
     * 인증 전 IP 단계 (로컬 카운터). 인스턴스별로 따로 센다
     */
    public record Ip(boolean enabled, String pathPattern, long capacity, Duration refillPeriod) {}

    /**
     * 인증 후 사용자 단계(Redis). 위에서 처음 맞는 규칙 하나만 적용한다.
     */
    public record Rule(String name, String pathPattern, long capacity, Duration refillPeriod) {}
}

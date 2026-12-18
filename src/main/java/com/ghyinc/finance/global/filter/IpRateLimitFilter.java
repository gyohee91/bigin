package com.ghyinc.finance.global.filter;

import com.ghyinc.finance.global.config.RateLimitProperties;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Duration;

/**
 * 인증 전 단계의 안전망. Redis 를 거치지 않고 인스턴스 로컬 카운터로만 센다.
 * 인스턴스별로 따로 세므로 실효 한도는 (설정값 x 파드 수) 이다. 정밀 제한은 UserRateLimiterFilter의 몫.
 * 클라이언트 IP는  getRemoteAddr()만 쓴다. X-Forwarded-For 해석은 서버 설정(Tomcat RemoteIpValue)이 막는다.
 */
@Component
public class IpRateLimitFilter extends OncePerRequestFilter {
    private final RateLimitProperties.Ip policy;
    private final RateLimitResponseWriter responseWriter;
    private final MeterRegistry meterRegistry;
    private final AntPathMatcher pathMatcher = new AntPathMatcher();

    // IP 키가 무한히 늘지 않도록 만료와 크기 상한을 둔다
    private final Cache<String, Bucket> buckets = Caffeine.newBuilder()
            .expireAfterAccess(Duration.ofMinutes(1))
            .maximumSize(100_000)
            .build();

    public IpRateLimitFilter(RateLimitProperties properties,
                             RateLimitResponseWriter responseWriter,
                             MeterRegistry meterRegistry) {
        this.policy = properties.ip();
        this.responseWriter = responseWriter;
        this.meterRegistry = meterRegistry;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !policy.enabled() || !pathMatcher.match(policy.pathPattern(), request.getRequestURI());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain) throws ServletException, IOException {
        String clientIp = request.getRemoteAddr();
        ConsumptionProbe probe = buckets.get(clientIp, k -> newBucket()).tryConsumeAndReturnRemaining(1);

        if (!probe.isConsumed()) {
            meterRegistry.counter("inbound.ratelimiter.rejected", "stage", "ip", "rule", "-").increment();
            logger.debug("IP rate limit exceeded: " + clientIp);    // 공격 중 로그 폭주를 막기 위해 debug
            responseWriter.write(response, probe.getNanosToWaitForRefill());
            return;
        }

        filterChain.doFilter(request, response);
    }

    private Bucket newBucket() {
        return Bucket.builder()
                .addLimit(limit ->
                        limit.capacity(policy.capacity()).refillGreedy(policy.capacity(), policy.refillPeriod()))
                .build();
    }
}

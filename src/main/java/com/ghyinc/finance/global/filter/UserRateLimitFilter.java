package com.ghyinc.finance.global.filter;

import com.ghyinc.finance.global.config.RateLimiterProperties;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.ConsumptionProbe;
import io.github.bucket4j.redis.redisson.cas.RedissonBasedProxyManager;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Duration;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * 인증 후 단계의 정밀 제한. SecurityFilterChain 안(JwtAuthenticationFilter)에서만 실행된다.
 * 키는 {규칙 이름, 인증된 사용자 식별자}. 인증되지 않은 요청(익명)은 건너뛰고 IP 필터에 맡긴다.
 * Redis 장애·포화 시에는 인스턴스 로컬 버킷으로 fallback한다(실효 한도는 설정값 x 파드 수)
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class UserRateLimitFilter extends OncePerRequestFilter {
    private final RedissonBasedProxyManager<String> bucket4jProxyManager;
    private final MeterRegistry meterRegistry;
    private final RateLimiterProperties properties;
    private final RateLimiterResponseWriter responseWriter;

    private final AntPathMatcher pathMatcher = new AntPathMatcher();

    private final Cache<String, Bucket> localBuckets = Caffeine.newBuilder()
            .expireAfterAccess(Duration.ofMinutes(1))
            .maximumSize(100_000)
            .build();

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain) throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        Optional<RateLimiterProperties.Rule> rule = findRule(request.getRequestURI());

        if (rule.isEmpty() || !isAuthenticatedUser(authentication)) {
            filterChain.doFilter(request, response);
            return;
        }

        String key = "rl:user:" + rule.get().name() + ":" + authentication.getName();
        ConsumptionProbe probe = tryConsume(key, rule.get());

        if (!probe.isConsumed()) {
            meterRegistry.counter("inbound.ratelimiter.rejected", "stage", "user", "rule", rule.get().name()).increment();
            responseWriter.write(response, probe.getNanosToWaitForRefill());
            return;
        }
        filterChain.doFilter(request, response);
    }

    private Optional<RateLimiterProperties.Rule> findRule(String uri) {
        return properties.user().stream()
                .filter(rule -> pathMatcher.match(rule.pathPattern(), uri))
                .findFirst();
    }

    private boolean isAuthenticatedUser(Authentication authentication) {
        return authentication != null
                ? authentication.isAuthenticated()
                : !(authentication instanceof AnonymousAuthenticationToken);
    }

    private ConsumptionProbe tryConsume(String key, RateLimiterProperties.Rule rule) {
        Supplier<BucketConfiguration> config = () -> BucketConfiguration.builder()
                .addLimit(limit -> limit.capacity(rule.capacity()).refillGreedy(rule.capacity(), rule.refillPeriod()))
                .build();

        try {
            // 토큰 부족은 예외가 아니므로 실패로 집계되지 않는다
            return bucket4jProxyManager.builder().build(key, config).tryConsumeAndReturnRemaining(1);
        } catch (RuntimeException e) {
            log.warn("Rate Limiter Redis 장애, 로컬 폴백 사용: {}", e.toString());
            return fallback(key, rule, "redis_error");
        }
    }

    private ConsumptionProbe fallback(String key, RateLimiterProperties.Rule rule, String reason) {
        meterRegistry.counter("inbound.ratelimiter.fallback", "reason", reason).increment();
        return localBuckets.get(key, k -> Bucket.builder()
                        .addLimit(limit -> limit.capacity(rule.capacity()).refillGreedy(rule.capacity(), rule.refillPeriod()))
                        .build())
                .tryConsumeAndReturnRemaining(1);
    }
}

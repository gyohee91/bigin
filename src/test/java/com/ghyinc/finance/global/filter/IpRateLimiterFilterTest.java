package com.ghyinc.finance.global.filter;

import com.ghyinc.finance.global.config.RateLimiterProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.ServletException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.IOException;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;


class IpRateLimiterFilterTest {
    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();

    private IpRateLimitFilter filter(long capacity) {
        RateLimiterProperties properties = new RateLimiterProperties(
                new RateLimiterProperties.Ip(true, "/api/**", capacity, Duration.ofHours(1)),
                List.of()
        );
        return new IpRateLimitFilter(properties, new RateLimiterResponseWriter(), meterRegistry);
    }

    private MockHttpServletResponse call(IpRateLimitFilter filter, String path, String remoteAddr, String xff) throws ServletException, IOException {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
        request.setRequestURI(path);
        request.setRemoteAddr(remoteAddr);
        if (xff != null)    request.addHeader("X-Forwarded-For", xff);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response;
    }

    @Test
    @DisplayName("용량을 넘으면 429, Retry-After는 1초 이상이고 거부 지표가 증가한다")
    void exceedsCapacity_returns429() throws ServletException, IOException {
        IpRateLimitFilter filter = filter(2);
        call(filter, "/api/loan/request-compare-loan", "1.1.1.1", null);
        call(filter, "/api/loan/request-compare-loan", "1.1.1.1", null);

        MockHttpServletResponse third = call(filter, "/api/loan/request-compare-loan", "1.1.1.1", null);

        assertThat(third.getStatus()).isEqualTo(429);
        assertThat(Long.parseLong(third.getHeader("Retry-After"))).isGreaterThanOrEqualTo(1L);
        assertThat(third.getContentAsString()).contains("Too Many Requests");
        assertThat(meterRegistry.get("inbound.ratelimiter.rejected").tag("stage", "ip").counter().count()).isEqualTo(1.0);
    }

    @Test
    @DisplayName("X-Forwarded-For를 바꿔도 우회되지 않는다 - 키는 getRemoteAddr() 이다")
    void spoofedForwardedHeader_isIgnored() throws ServletException, IOException {
        IpRateLimitFilter filter = filter(1);
        call(filter, "/api/loan/request-compare-loan", "1.1.1.1", "9.9.9.1");

        MockHttpServletResponse second = call(filter, "/api/loan/request-compare-loan", "1.1.1.1", "9.9.9.2");

        assertThat(second.getStatus()).isEqualTo(429);
    }

    @Test
    @DisplayName("서로 다른 IP는 독립적으로 센다")
    void differentIps_areIndependent() throws ServletException, IOException {
        IpRateLimitFilter filter = filter(1);
        call(filter, "/api/loan/request-compare-loan", "1.1.1.1", null);

        assertThat(call(filter, "/api/loan/request-compare-loan", "2.2.2.2", null).getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("대상 경로가 아니면 제한하지 않는다")
    void nonTargetPath_passesThrough() throws ServletException, IOException {
        IpRateLimitFilter filter = filter(1);
        call(filter, "/actuator/health", "1.1.1.1", null);

        assertThat(call(filter, "/actuator/health", "1.1.1.1", null).getStatus()).isEqualTo(200);
    }
}
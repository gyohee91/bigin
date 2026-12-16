package com.ghyinc.finance.global.config;

import com.ghyinc.finance.global.filter.IpRateLimitFilter;
import com.ghyinc.finance.global.filter.UserRateLimitFilter;
import org.springframework.boot.autoconfigure.security.SecurityProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RateLimitFilterConfig {
    /**
     * Spring Security 체인(기본 - 100) 앞에서 실행: 인증·Redis 호출 전에 걸러낸다
     */
    @Bean
    public FilterRegistrationBean<IpRateLimitFilter> ipRateLimitFilterRegistration(IpRateLimitFilter filter) {
        FilterRegistrationBean<IpRateLimitFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setOrder(SecurityProperties.DEFAULT_FILTER_ORDER - 10);
        return registration;
    }

    /**
     * SecurityFilterChain 안에서만 실행한다. 서블릿 컨테이너에 자동 등록되지 않게 끈다
     */
    @Bean
    public FilterRegistrationBean<UserRateLimitFilter> userRateLimiterRegistration(UserRateLimitFilter filter) {
        FilterRegistrationBean<UserRateLimitFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }
}

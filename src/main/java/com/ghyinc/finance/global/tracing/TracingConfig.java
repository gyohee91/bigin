package com.ghyinc.finance.global.tracing;

import io.micrometer.observation.ObservationPredicate;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.contextpropagation.ObservationThreadLocalAccessor;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.scheduling.support.ScheduledTaskObservationContext;

import java.util.List;

@Configuration
public class TracingConfig {
    private static final List<String> IGNORED_URI_PREFIXES = List.of(
            "/actuator", "/swagger-ui", "/v3/api-docs", "/api-docs", "/h2-console", "/favicon.ico");

    /**
     * actuator 스크랩(Prometheus 15초 주기)이 trace를 오염시키지 않게 제외
     */
    @Bean
    ObservationPredicate ignoreActuator() {
        return (name, context) -> {
            // @Scheduled 작업은 요청 흐름이 아니므로 trace 제외 (메트릭/로그로 관찰)
            if (context instanceof ScheduledTaskObservationContext) return false;
            if (context instanceof ServerRequestObservationContext ctx) {
                String uri = ctx.getCarrier().getRequestURI();
                return IGNORED_URI_PREFIXES.stream().noneMatch(uri::startsWith);
            }
            return true;
        };
    }

    /**
     * Boot가 이미 연결하면 중복이어도 무해
     */
    @Bean
    InitializingBean observationAccessor(ObservationRegistry registry) {
        return () -> ObservationThreadLocalAccessor.getInstance().setObservationRegistry(registry);
    }
}

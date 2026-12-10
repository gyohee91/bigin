package com.ghyinc.finance.global.tracing;

import io.micrometer.observation.ObservationPredicate;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.contextpropagation.ObservationThreadLocalAccessor;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.server.observation.ServerRequestObservationContext;

@Configuration
public class TracingConfig {
    /**
     * actuator 스크랩(Prometheus 15초 주기)이 trace를 오염시키지 않게 제외
     */
    @Bean
    ObservationPredicate ignoreActuator() {
        return (name, context) -> context instanceof ServerRequestObservationContext ctx
                && ctx.getCarrier().getRequestURI().startsWith("/actuator");
    }

    /**
     * Boot가 이미 연결하면 중복이어도 무해
     */
    @Bean
    InitializingBean observationAccessor(ObservationRegistry registry) {
        return () -> ObservationThreadLocalAccessor.getInstance().setObservationRegistry(registry);
    }
}

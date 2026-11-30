package com.ghyinc.finance.global.metrics;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.ServerHttpObservationFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.ModelAndView;

/**
 * 예외를 처리하지 않고 http.server.requests의 exception 태그에만 실어준다.
 * 응답 생성은 기존 GlobalExceptionHandler가 그대로 담당한다.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class ExceptionMetricsResolver implements HandlerExceptionResolver {
    @Override
    public ModelAndView resolveException(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        ServerHttpObservationFilter.findObservationContext(request)
                .ifPresent(context -> context.setError(ex));
        return null;
    }
}

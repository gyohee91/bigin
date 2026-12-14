package com.ghyinc.finance.global.tracing;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import org.slf4j.MDC;
import org.slf4j.Marker;

/**
 * 로그를 찍는 시점의 "현재 span"의 traceId/spanId를 MDC에 반영한다.
 * 현재 span이 없으면 MDC에서 제거한다.
 * <p>
 * LogBack은 이벤트를 만들 때 호출 스레드의 MDC를 복사하므로, 이 필터가 MDC를 먼저 채워 두면
 * CONSOLE(%X)과 FILE(JSON, includeMdcKeyName) 모두 같은 값을 쓴다.
 */
public class TraceMdcTurboFilter extends TurboFilter {
    private static final String TRACE_ID = "traceId";
    private static final String SPAN_ID = "spanId";

    @Override
    public FilterReply decide(Marker marker, Logger logger, Level level, String s, Object[] objects, Throwable throwable) {
        // 어치파 출력되지 않을 로그는 건너뛴다 (TurboFilter는 레벨 검사보다 먼저 호출된다)
        if (!level.isGreaterOrEqual(logger.getEffectiveLevel()))    return FilterReply.NEUTRAL;

        SpanContext spanContext = Span.current().getSpanContext();
        if (spanContext.isValid()) {
            putIfChanged(TRACE_ID, spanContext.getTraceId());
            putIfChanged(SPAN_ID, spanContext.getSpanId());
        } else {
            if (MDC.get(TRACE_ID) != null)  MDC.remove(TRACE_ID);
            if (MDC.get(SPAN_ID) != null)   MDC.remove(SPAN_ID);
        }

        return FilterReply.NEUTRAL;
    }

    private static void putIfChanged(String key, String value) {
        if (!value.equals(MDC.get(key)))    MDC.put(key, value);
    }
}

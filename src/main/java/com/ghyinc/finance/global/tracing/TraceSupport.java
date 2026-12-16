package com.ghyinc.finance.global.tracing;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.*;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import io.opentelemetry.context.propagation.TextMapGetter;
import io.opentelemetry.context.propagation.TextMapPropagator;
import io.opentelemetry.context.propagation.TextMapSetter;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.header.Headers;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;

import javax.annotation.Nullable;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

import static com.ghyinc.finance.global.common.LoggingConstants.INQUIRY_NO_KEY;

@Component
public class TraceSupport {
    private static final TextMapPropagator W3C = W3CTraceContextPropagator.getInstance();
    private static final TextMapSetter<Map<String, String>> SETTER = (carrier, key, value) -> carrier.put(key, value);
    private static final TextMapGetter<Map<String, String>> GETTER = new TextMapGetter<>() {
        @Override
        public Iterable<String> keys(Map<String, String> carrier) {
            return carrier.keySet();
        }

        @Nullable
        @Override
        public String get(@Nullable Map<String, String> carrier, String key) {
            return carrier == null ? null : carrier.get(key);
        }
    };

    private final Tracer tracer;

    public TraceSupport(OpenTelemetry otel) {
        this.tracer = otel.getTracer("com.ghyinc.finance.bigin");
    }

    /**
     * 현재 context를 W3C traceparent 문자열로. span이 없으면 null
     */
    public String currentTraceparent() {
        return toTraceparent(Context.current());
    }

    public String traceparentOf(Span span) {
        return toTraceparent(Context.current().with(span));
    }

    /**
     * Kafka 레코드 헤더에서 traceparent 추출. 없으면 null
     */
    public String traceparentFrom(Headers headers) {
        if (headers == null)    return null;
        Header header = headers.lastHeader("traceparent");
        return header == null ? null : new String(header.value(), StandardCharsets.UTF_8);
    }

    private String toTraceparent(Context context) {
        if (!Span.fromContext(context).getSpanContext().isValid())  return null;
        Map<String, String> carrier = new HashMap<>();
        W3C.inject(context, carrier, SETTER);
        return carrier.get("traceparent");
    }

    private Context extract(String traceparent) {
        return W3C.extract(Context.root(), Map.of("traceparent", traceparent), GETTER);
    }

    /**
     * 현재 span의 자식. attr은 key, value, key, value, ... 순서 (value가 null이면 해당 속성은 생략)
     */
    public Span startChild(String name, Object... attr) {
        return this.setAttributes(tracer.spanBuilder(name).startSpan(), attr);
    }

    /**
     * 저장해둔 traceparent를 부모로 복원 (없으면 현재 context의 자식)
     */
    public Span startFrom(String name, String traceparent, Object... attrs) {
        SpanBuilder spanBuilder = tracer.spanBuilder(name);
        if (traceparent != null && !traceparent.isBlank())  spanBuilder.setParent(extract(traceparent));
        return this.setAttributes(spanBuilder.startSpan(), attrs);
    }

    /**
     * 현재 span의 자식으로 만들되, 저장해 둔 span을 link로 연결
     */
    public Span startLinked(String name, String linkedTraceparent, Object... attrs) {
        SpanBuilder spanBuilder = tracer.spanBuilder(name);
        if (linkedTraceparent != null && !linkedTraceparent.isBlank()) {
            SpanContext spanContext = Span.fromContext(extract(linkedTraceparent)).getSpanContext();
            if (spanContext.isValid())  spanBuilder.addLink(spanContext);
        }
        return this.setAttributes(spanBuilder.startSpan(), attrs);
    }

    /**
     * Kafka consume span. 부모는 레코드 헤더의 traceparent, 속성은 토픽/파티션/오프셋 + MDC의 inquiryNo
     */
    public Span startConsume(String name, ConsumerRecord<?, ?> record) {
        return this.startFrom(name, this.traceparentFrom(record.headers()), // 재시도 토픽이면 토픽명이 달라 구분됨
                "messaging.destination.name", record.topic(),
                "messaging.kafka.partition", record.partition(),
                "messaging.kafka.offset", record.offset(),
                "inquiry.no", MDC.get(INQUIRY_NO_KEY));
    }

    /**
     * key, value 쌍으로 속성 설정. 타입은 기존과 동일하게 유지된다.
     * (Boolean -> boolean, 정수 -> long, 실수 -> double, 그 외 -> String). value가 null이면 생략.
     * 관측 코드가 업무 흐름을 깨면 안 되므로 쌍이 안 맞는 마지막 key는 조용히 무시된다.
     */
    public Span setAttributes(Span span, Object... attrs) {
        for (int i = 0; i < attrs.length; i += 2) {
            String key = String.valueOf(attrs[i]);
            Object value = attrs[i + 1];
            if (value == null)  continue;

            if (value instanceof Boolean b) {
                span.setAttribute(key, b.booleanValue());
            } else if (value instanceof Integer || value instanceof Long || value instanceof Short || value instanceof Byte) {
                span.setAttribute(key, ((Number) value).longValue());
            } else if (value instanceof Float || value instanceof Double) {
                span.setAttribute(key, ((Number) value).doubleValue());
            } else {
                span.setAttribute(key, String.valueOf(value));
            }
        }
        return span;
    }

    public void inSpan(Span span, Runnable body) {
        try(Scope ignored = span.makeCurrent()) {
            body.run();
        } catch (RuntimeException e) {
            span.recordException(e);
            span.setStatus(StatusCode.ERROR);
            throw e;
        } finally {
            span.end();
        }
    }

    public <T> T inSpan(Span span, Supplier<T> body) {
        try(Scope ignored = span.makeCurrent()) {
            return body.get();
        } catch (RuntimeException e) {
            span.recordException(e);
            span.setStatus(StatusCode.ERROR);
            throw e;
        } finally {
            span.end();
        }
    }
}

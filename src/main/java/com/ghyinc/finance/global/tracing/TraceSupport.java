package com.ghyinc.finance.global.tracing;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.*;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import io.opentelemetry.context.propagation.TextMapGetter;
import io.opentelemetry.context.propagation.TextMapPropagator;
import io.opentelemetry.context.propagation.TextMapSetter;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.header.Headers;
import org.springframework.stereotype.Component;

import javax.annotation.Nullable;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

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
     * 현재 span의 자식
     */
    public Span startChild(String name) {
        return tracer.spanBuilder(name).startSpan();
    }

    /**
     * 저장해둔 traceparent를 부모로 복원 (없으면 현재 context의 자식)
     */
    public Span startFrom(String name, String traceparent) {
        SpanBuilder spanBuilder = tracer.spanBuilder(name);
        if (traceparent != null && !traceparent.isBlank())  spanBuilder.setParent(extract(traceparent));
        return spanBuilder.startSpan();
    }

    /**
     * 현재 span의 자식으로 만들되, 저장해 둔 span을 link로 연결
     */
    public Span startLinked(String name, String linkedTraceparent) {
        SpanBuilder spanBuilder = tracer.spanBuilder(name);
        if (linkedTraceparent != null && !linkedTraceparent.isBlank()) {
            SpanContext spanContext = Span.fromContext(extract(linkedTraceparent)).getSpanContext();
            if (spanContext.isValid())  spanBuilder.addLink(spanContext);
        }
        return spanBuilder.startSpan();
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

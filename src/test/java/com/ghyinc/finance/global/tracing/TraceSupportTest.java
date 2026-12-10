package com.ghyinc.finance.global.tracing;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TraceSupportTest {
    private InMemorySpanExporter exporter;
    private SdkTracerProvider provider;
    private TraceSupport support;

    @BeforeEach
    void setUp() {
        exporter = InMemorySpanExporter.create();
        provider = SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(exporter)).build();
        support = new TraceSupport(OpenTelemetrySdk.builder().setTracerProvider(provider).build());
    }

    @AfterEach
    void tearDown() {
        provider.close();
    }

    private SpanData spanNamed(String name) {
        return exporter.getFinishedSpanItems().stream()
                .filter(s -> s.getName().equals(name)).findFirst().orElseThrow();
    }

    @Test
    void currentTraceparent_spanIsAbsent_returnsNull() {
        assertThat(support.currentTraceparent()).isNull();
    }

    @Test
    void startFrom_restoresParentFromTraceparent() {
        Span parent = support.startChild("parent");
        String tp = support.traceparentOf(parent);
        parent.end();

        support.startFrom("child", tp).end();

        SpanData child = spanNamed("child");
        assertThat(child.getTraceId()).isEqualTo(parent.getSpanContext().getTraceId());
        assertThat(child.getParentSpanId()).isEqualTo(parent.getSpanContext().getSpanId());
    }

    @Test
    void startLinked_addsLink_andKeepsOwnTrace() {
        Span linked = support.startChild("partner.inquire");
        String tp = support.traceparentOf(linked);
        linked.end();

        support.startLinked("partner.callback", tp).end();

        SpanData cb = spanNamed("partner.callback");
        assertThat(cb.getLinks()).hasSize(1);
        assertThat(cb.getLinks().get(0).getSpanContext().getSpanId())
                .isEqualTo(linked.getSpanContext().getSpanId());
        assertThat(cb.getTraceId()).isNotEqualTo(linked.getSpanContext().getTraceId());
    }

    @Test
    void startLinked_invalidOrNullTraceparent_addsNoLink() {
        support.startLinked("a", null).end();
        support.startLinked("b", "garbage").end();
        assertThat(spanNamed("a").getLinks()).isEmpty();
        assertThat(spanNamed("b").getLinks()).isEmpty();
    }

    @Test
    void inSpan_exception_recordsErrorRethrowsAndEndsSpan() {
        Span span = support.startChild("boom");
        assertThatThrownBy(() -> support.inSpan(span, () -> { throw new IllegalStateException("x"); }))
                .isInstanceOf(IllegalStateException.class);
        SpanData d = spanNamed("boom");
        assertThat(d.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
        assertThat(d.getEvents()).anyMatch(e -> e.getName().equals("exception"));
    }
}
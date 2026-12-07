package com.ghyinc.finance.domain.errormonitor.alert;

import com.ghyinc.finance.domain.errormonitor.config.ErrorMonitorProperties;
import com.ghyinc.finance.domain.errormonitor.detector.DetectionResult;
import com.ghyinc.finance.domain.errormonitor.enums.DetectedBy;
import com.ghyinc.finance.domain.errormonitor.support.ErrorType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class DoorayAlertSenderTest {
    MockRestServiceServer server;
    DoorayAlertSender sender;

    static final String URL = "https://hook.dooray.example/services/SECRET-TOKEN";

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        sender = new DoorayAlertSender(builder.build(), URL);
    }

    private static AlertMessage message(DetectedBy by, String sample) {
        return AlertMessage.builder()
                .detection(new DetectionResult(DetectionResult.Decision.FIRED, ErrorType.of("HTTP_5XX:NullPointerException"), 12, 10, by, "token"))
                .windowSeconds(60)
                .occurredAt(Instant.parse("2026-11-30T07:04:12Z"))
                .requestId("req-1")
                .sampleMessage(sample)
                .build();
    }

    @Test
    @DisplayName("웹훅 URL로 POST 하고 text 에 errorType/건수/임계값/requestId 를 담는다")
    void send_postsFormattedText() {
        server.expect(requestTo(URL))
                .andExpect(method(POST))
                .andExpect(jsonPath("$.text", containsString("HTTP_5XX:NullPointerException")))
                .andExpect(jsonPath("$.text", containsString("약 12건 / 60초 (임계값 10)")))
                .andExpect(jsonPath("$.text", containsString("req-1")))
                .andExpect(jsonPath("$.text", containsString("2026-11-30 16:04:12")))   // KST
                .andRespond(withSuccess());

        sender.send(message(DetectedBy.REDIS, "boom"));

        server.verify();
    }

    @Test
    @DisplayName("DB_FALLBACK 감지는 알림 본문에 표시된다")
    void toText_marksDbFallback() {
        assertThat(DoorayAlertSender.toText(message(DetectedBy.DB_FALLBACK, null)))
                .contains("DB_FALLBACK");
    }

    @Test
    @DisplayName("샘플 메시지는 한 줄 200자로 잘린다")
    void toText_truncatesSample() {
        String longSample = "line1\nline2 " + "x".repeat(500);

        String text = DoorayAlertSender.toText(message(DetectedBy.REDIS, longSample));

        assertThat(text).contains("line1 line2");
        assertThat(text).doesNotContain("\nline2");
        assertThat(text).endsWith("...");
        assertThat(text.length()).isLessThan(500);
    }

    @Test
    @DisplayName("HTTP 오류는 상태코드만 담은 AlertSendException 으로 바뀐다")
    void httpError_isWrapped() {
        server.expect(requestTo(URL)).andRespond(withServerError());

        assertThatThrownBy(() -> sender.send(message(DetectedBy.REDIS, "x")))
                .isInstanceOf(AlertSendException.class)
                .hasMessageContaining("HTTP 500")
                .hasMessageNotContaining("SECRET-TOKEN");
    }

    @Test
    @DisplayName("I/O 오류의 메시지에 웹훅 URL(토큰)이 노출되지 않는다")
    void ioError_doesNotLeakUrl() {
        server.expect(requestTo(URL)).andRespond(request -> {
            throw new IOException("connect failed: " + URL);
        });

        assertThatThrownBy(() -> sender.send(message(DetectedBy.REDIS, "x")))
                .isInstanceOf(AlertSendException.class)
                .hasMessageContaining("IOException")
                .hasMessageNotContaining("SECRET-TOKEN");
    }

    @Test
    @DisplayName("webhook URL 이 비어 있으면 생성 시점에 실패한다")
    void blankUrl_failsFast() {
        assertThatThrownBy(() -> new DoorayAlertSender(RestClient.create(), " "))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new DoorayAlertSender(RestClient.create(), null))
                .isInstanceOf(IllegalStateException.class);
    }

    @Configuration
    @EnableConfigurationProperties(ErrorMonitorProperties.class)
    static class PropertiesConfig {
    }

    @Nested
    @DisplayName("AlertSender 빈 선택 (error-monitor.dooray.enabled)")
    class BeanSelection {
        private final ApplicationContextRunner runner = new ApplicationContextRunner()
                .withUserConfiguration(PropertiesConfig.class, LogAlertSender.class, DoorayAlertSender.class);

        @Test
        @DisplayName("설정이 없으면 LogAlertSender")
        void default_isLogSender() {
            runner.run(context -> {
                assertThat(context).hasSingleBean(AlertSender.class);
                assertThat(context).hasSingleBean(LogAlertSender.class);
            });
        }

        @Test
        @DisplayName("enabled=true + URL 이 있으면 DoorayAlertSender 하나만 등록된다")
        void enabled_isDoorayOnly() {
            runner.withPropertyValues(
                            "error-monitor.dooray.enabled=true",
                            "error-monitor.dooray.webhook-url=" + URL)
                    .run(context -> {
                        assertThat(context).hasSingleBean(AlertSender.class);
                        assertThat(context).hasSingleBean(DoorayAlertSender.class);
                    });
        }

        @Test
        @DisplayName("enabled=true 인데 URL 이 없으면 컨텍스트 기동이 실패한다")
        void enabledWithoutUrl_failsStartup() {
            runner.withPropertyValues("error-monitor.dooray.enabled=true")
                    .run(context -> assertThat(context).hasFailed());
        }
    }

    @Test
    @DisplayName("404 같은 4xx 는 재시도 대상이 아닌 AlertPermanentFailureException 이다")
    void clientError_isPermanent() {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.NOT_FOUND));

        assertThatThrownBy(() -> sender.send(message(DetectedBy.REDIS, "x")))
                .isInstanceOf(AlertPermanentFailureException.class)
                .hasMessageContaining("HTTP 404")
                .hasMessageNotContaining("SECRET-TOKEN");
    }

    @Test
    @DisplayName("429 는 일시적이므로 재시도 대상(AlertSendException)으로 남는다")
    void tooManyRequests_isRetryable() {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));

        assertThatThrownBy(() -> sender.send(message(DetectedBy.REDIS, "x")))
                .isInstanceOf(AlertSendException.class)
                .isNotInstanceOf(AlertPermanentFailureException.class);
    }
}
package com.ghyinc.finance.domain.errormonitor.alert;

import com.ghyinc.finance.domain.errormonitor.config.ErrorMonitorProperties;
import com.ghyinc.finance.domain.errormonitor.detector.DetectionResult;
import com.ghyinc.finance.domain.errormonitor.enums.DetectedBy;
import com.ghyinc.finance.domain.errormonitor.support.ErrorMonitorTime;
import com.ghyinc.finance.domain.errormonitor.support.ErrorTypes;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.time.Duration;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

/**
 * Dooray 메신저 Incoming Webhook 발송
 *
 * <p>Webhook URL 자체가 인증 토큰이다. 예외 메시지에 URL이 섞여 로그와 DB(failReason)에 남지 않도록,
 * 발송 실패 사유는 예외 종류와 HTTP 상태만으로 직접 만든다.</p>
 */
@Component
@ConditionalOnProperty(prefix = "error-monitor.dooray", name = "enabled", havingValue = "true")
public class DoorayAlertSender implements AlertSender {
    private final RestClient restClient;
    private final String webhookUrl;

    private static final String BOT_NAME = "bigin-error-monitor";
    private static final int SAMPLE_MAX_LENGTH = 200;
    private static final int GROUP_LIST_LIMIT = 20;     // Dooray 메시지가 지나치게 길어지지 않도록
    private static final DateTimeFormatter TIME_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ErrorMonitorTime.ZONE);

    @Autowired
    public DoorayAlertSender(ErrorMonitorProperties properties) {
        this(defaultRestClient(), properties.getDooray().getWebhookUrl());
    }

    /**
     * 테스트에서 RestClient 교체하기 위한 생성자
     */
    DoorayAlertSender(RestClient restClient, String webhookUrl) {
        if (webhookUrl == null || webhookUrl.isBlank()) {
            throw new IllegalStateException("error-monitor.dooray.enabled=true 이면 webhook-url(DOORAY_WEBHOOK_URL)이 필요합니다.");
        }
        this.restClient = restClient;
        this.webhookUrl = webhookUrl;
    }

    private static RestClient defaultRestClient() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(2));
        factory.setReadTimeout(Duration.ofSeconds(3));
        return RestClient.builder().requestFactory(factory).build();
    }

    @Override
    public void send(AlertMessage message) throws AlertSendException {
        try {
            restClient.post()
                    .uri(webhookUrl)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("botName", BOT_NAME, "text", toText(message)))
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            String reason = "Dooray 발송 실패: HTTP " + status;
            // 4xx는 재시도해도 같은 결과다 (URL 오류, 권한 등). 408/429는 일시적으므로 재시도 대상으로 둔다.
            if (e.getStatusCode().is4xxClientError() && status != 408 && status != 429)
                throw new AlertPermanentFailureException(reason, e);
            throw new AlertSendException(reason, e);
        } catch (ResourceAccessException e) {
            // 메시지에 URL(토큰)이 포함되므로 원인 클래스명만 남긴다
            Throwable cause = e.getCause() == null ? e : e.getCause();
            throw new AlertSendException("Dooray 발송 실패: " + cause.getClass().getSimpleName(), e);
        } catch (RestClientException e) {
            throw new AlertSendException("Dooray 발송 실패: " + e.getMessage(), e);
        }
    }

    static String toText(AlertMessage message) {
        if (message instanceof GroupAlert group) {
            return toGroupText(group);
        }
        DetectionResult detection = message.detection();
        StringBuilder text = new StringBuilder();
        text.append("[에러 급증 감지] ").append(detection.errorType()).append('\n')
                .append("- 건수: 약 ").append(detection.estimatedCount()).append("건 / ")
                .append(message.windowSeconds()).append("초 (임계값 ").append(detection.threshold()).append(")\n")
                .append("- 감지: ").append(detection.detectedBy() == DetectedBy.DB_FALLBACK ? "DB_FALLBACK (Redis 장애, 지연 중복 가능)" : detection.detectedBy()).append('\n')
                .append("- 발생: ").append(TIME_FORMATTER.format(message.occurredAt()));

        if (message.requestId() != null)
            text.append("\n- requestId: ").append(message.requestId());
        if (message.sampleMessage() != null && !message.sampleMessage().isBlank()) {
            String sample = message.sampleMessage().replaceAll("\\s+", " ");
            if (sample.length() > SAMPLE_MAX_LENGTH) {
                sample = sample.substring(0, SAMPLE_MAX_LENGTH) + "...";
            }
            text.append("\n- 샘플: ").append(sample);
        }
        return text.toString();
    }

    static String toGroupText(GroupAlert message) {
        List<SingleAlert> members = message.members();
        int total = members.size() + message.omittedCount();
        StringBuilder text = new StringBuilder();
        text.append("[에러 급증 감지] ").append(ErrorTypes.categoryOf(message.errorType()))
                .append(" - 직전 알림 이후 ").append(total).append("개 항목 추가\n")
                .append("- 기준: 최근 ").append(message.windowSeconds()).append("초\n")
                .append("- 최초 발생: ").append(TIME_FORMATTER.format(message.occurredAt())).append('\n')
                .append("- 항목:");

        members.stream().limit(GROUP_LIST_LIMIT).forEach(m -> text
                .append("\n  · ").append(m.errorType())
                .append(" (약 ").append(m.detection().estimatedCount()).append("건, 임계값 ")
                .append(m.detection().threshold()).append(')'));

        int hidden = total - Math.min(members.size(), GROUP_LIST_LIMIT);
        if (hidden > 0) {
            text.append("\n  · 외 ").append(hidden).append("개");
        }
        if (members.stream().anyMatch(m -> m.detection().detectedBy() == DetectedBy.DB_FALLBACK)) {
            text.append("\n- 감지: 일부 DB_FALLBACK (Redis 장애, 지연 중복 가능)");
        }
        return text.toString();
    }
}

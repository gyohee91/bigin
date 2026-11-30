package com.ghyinc.finance.domain.errormonitor.alert;

import com.ghyinc.finance.domain.errormonitor.config.ErrorMonitorProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.time.Duration;
import java.util.Map;

@Component
@ConditionalOnProperty(name = "error.monitor.dooray.enabled", havingValue = "true")
public class DoorayAlertSender implements AlertSender {
    private final RestClient restClient;
    private final String webhookUrl;

    public DoorayAlertSender(ErrorMonitorProperties properties) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(2));
        factory.setReadTimeout(Duration.ofSeconds(3));
        this.restClient = RestClient.builder().requestFactory(factory).build();
        this.webhookUrl = properties.getDooray().getWebhookUrl();
    }

    @Override
    public void send(AlertMessage message) throws AlertSendException {
        String text = "";
        try {
            restClient.post()
                    .uri(webhookUrl)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("text", text))
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientException e) {
            throw new AlertSendException("Dooray 발송 실패: " + e.getMessage(), e);
        }
    }
}

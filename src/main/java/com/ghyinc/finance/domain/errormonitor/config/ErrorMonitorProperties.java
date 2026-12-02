package com.ghyinc.finance.domain.errormonitor.config;

import com.ghyinc.finance.domain.errormonitor.support.ErrorTypes;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.HashMap;
import java.util.Map;

@Getter
@Setter
@ConfigurationProperties(prefix = "error-monitor")
public class ErrorMonitorProperties {
    private boolean enabled = true;
    private int windowSeconds = 60;
    private long defaultThreshold = 10;
    private int cooldownSeconds = 300;
    private int fallbackQueryIntervalSeconds = 10;
    private int messageMaxLength = 500;
    private Map<String, Long> thresholds = new HashMap<>();

    private Dooray dooray = new Dooray();
    private Alert alert = new Alert();
    private Persist persist = new Persist();

    @Getter
    @Setter
    public static class Dooray {
        private boolean enabled = false;
        private String webhookUrl;
    }

    @Getter
    @Setter
    public static class Alert {
        /** 같은 카테고리의 알림을 묶는 시간(초). 첫 알림은 즉시 나가고, 이 시간동안 쌓인 것은 요약 1건으로 나간다. 0 이하면 묶지 않는다. */
        private int groupWindowSeconds = 10;
        /** 한 번의 요약에 담을 최대 errorType 수. 넘는 분은 "외 N개"로만 센다. */
        private int groupMaxMembers = 50;
    }

    @Getter
    @Setter
    public static class Persist {
        /** 저장 대기 큐 용량. 가득 차면 새 이벤트의 이력은 버린다 (감지/알림에는 영향 없음) */
        private int queueCapacity = 10_000;
        /** 한 번의 saveAll()에 담는 최대 건수 */
        private int batchSize = 200;
        /** 큐를 비우는 주기(ms) */
        private long flushIntervalMs = 1_000;
    }

    public long thresholdOf(String errorType) {
        Long exact = thresholds.get(errorType);
        if (exact != null) {
            return exact;
        }
        return thresholds.getOrDefault(ErrorTypes.categoryOf(errorType), defaultThreshold);
    }
}

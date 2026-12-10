package com.ghyinc.finance.domain.errormonitor.config;

import com.ghyinc.finance.domain.errormonitor.enums.ErrorCategory;
import com.ghyinc.finance.domain.errormonitor.support.ErrorType;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Min;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * 잘못된 값이면 기동 시점에 BindValidationException으로 실패한다
 * window-seconds=0같은 값이 런타임 감지 경로(ArithmeticException)에서 터지면 "Redis 장애"로 오인되어
 * DB 폴백으로 조용히 열화되기 때문이다.
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "error-monitor")
public class ErrorMonitorProperties {
    private boolean enabled = true;
    @Min(1)
    private int windowSeconds = 60;
    @Min(1)
    private long defaultThreshold = 10;
    @Min(1)
    private int cooldownSeconds = 300;
    @Min(1)
    private int fallbackQueryIntervalSeconds = 10;
    @Min(1)
    private int messageMaxLength = 500;
    private Map<String, @Min(1) Long> thresholds = new HashMap<>();

    @Valid
    private Dooray dooray = new Dooray();
    @Valid
    private Alert alert = new Alert();
    @Valid
    private Persist persist = new Persist();
    @Valid
    private Retention retention = new Retention();

    /** errormonitor가 처리할 카테고리. 나머지는 APM 등 다른 도구가 담당한다. 설정이 없으면 전부 */
    private Set<ErrorCategory> enableCategories = EnumSet.allOf(ErrorCategory.class);

    @Getter
    @Setter
    public static class Dooray {
        private boolean enabled = false;
        private String webhookUrl;

        @AssertTrue(message = "error-monitor.dooray.enabled=true 이면 webhook-url 이 필요합니다")
        public boolean isWebhookUrlConfigured() {
            return !enabled || (webhookUrl != null && !webhookUrl.isBlank());
        }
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
        @Min(1)
        private int queueCapacity = 10_000;
        /** 한 번의 saveAll()에 담는 최대 건수 */
        @Min(1)
        private int batchSize = 200;
        /** 큐를 비우는 주기(ms) */
        @Min(1)
        private long flushIntervalMs = 1_000;
        /**
         * errorType별 분당 이력 저장 상한. 넘는 이벤트의 이력은 버린다(감지에는 영향 없음). 0 이하면 샘플링 안함.
         * 상한은 해당 타입의 임계값 아래로는 내려가지 않는다 (DB Fallback이 저장 건수로 임계값을 판단하므로)
         */
        private int samplePerTypePerMinute = 200;
    }

    @Getter
    @Setter
    public static class Retention {
        private boolean enabled = true;
        /** error_event 보존 일수. 0 이하면 삭제하지 않는다 */
        private int eventDays = 7;
        /** error_alert_history 보존 일수. 0 이하면 삭제하지 않는다 */
        private int alertHistoryDays = 30;
        /** 한 번 지우는 건수 (Oracle IN 절 1000건 제한 아래로) */
        @Min(1)
        private int batchSize = 500;
        /** 한 번 실행에서 처리할 최대 배치 수 */
        @Min(1)
        private int maxBatchesPerRun = 1_000;
    }

    public boolean isCategoryEnabled(ErrorType errorType) {
        return enableCategories.contains(errorType.errorCategory());
    }

    public long thresholdOf(ErrorType errorType) {
        // 구체적인 것부터: 전체 값 → '.' 앞부분 → 카테고리 → 기본값
        String key = errorType.value();
        while (true) {
            Long found = thresholds.get(key);
            if (found != null)  return found;
            int dot = key.lastIndexOf('.');
            if (dot < 0)    break;
            key = key.substring(0, dot);
        }
        return thresholds.getOrDefault(errorType.category(), defaultThreshold);
    }
}

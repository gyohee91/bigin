package com.ghyinc.finance.domain.errormonitor.config;

import com.ghyinc.finance.domain.errormonitor.enums.ErrorCategory;
import com.ghyinc.finance.domain.errormonitor.support.ErrorType;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static com.ghyinc.finance.global.monitor.LoanFailure.CALLBACK_INVALID;
import static com.ghyinc.finance.global.monitor.LoanFailure.LIMIT_INQUIRY_FAILED;
import static org.assertj.core.api.Assertions.assertThat;

class ErrorMonitorPropertiesTest {
    static Validator validator;

    @BeforeAll
    static void init() {
        validator = Validation.buildDefaultValidatorFactory().getValidator();
    }

    private Set<String> invalidPaths(ErrorMonitorProperties properties) {
        Set<ConstraintViolation<ErrorMonitorProperties>> violations = validator.validate(properties);
        return violations.stream().map(v -> v.getPropertyPath().toString())
                .collect(Collectors.toSet());
    }

    @Test
    @DisplayName("기본 값은 검증을 통과한다")
    void default_areValid() {
        assertThat(validator.validate(new ErrorMonitorProperties())).isEmpty();
    }

    @Test
    @DisplayName("window-seconds가 0 이하이면 위반이다 (감지 경로 ArithmeticException 방지)")
    void windowSeconds_zero_isInvalid() {
        ErrorMonitorProperties properties = new ErrorMonitorProperties();
        properties.setWindowSeconds(0);

        assertThat(invalidPaths(properties)).containsExactly("windowSeconds");
    }

    @Test
    @DisplayName("")
    void otherPositiveValues_areInvalid() {
        ErrorMonitorProperties properties = new ErrorMonitorProperties();
        properties.setCooldownSeconds(0);
        properties.setDefaultThreshold(-1);
        properties.getThresholds().put("DLQ", 0L);

        assertThat(invalidPaths(properties))
                .contains("cooldownSeconds", "defaultThreshold")
                .anyMatch(path -> path.startsWith("thresholds"));
    }

    @Test
    @DisplayName("중첩 설정(persist, retention)도 검증된다")
    void nested_isValidated() {
        ErrorMonitorProperties properties = new ErrorMonitorProperties();
        properties.getPersist().setQueueCapacity(0);
        properties.getRetention().setBatchSize(0);

        assertThat(invalidPaths(properties)).contains("persist.queueCapacity", "retention.batchSize");
    }

    @Test
    @DisplayName("0 이하가 '끔'으로 문서화된 값은 통과한다")
    void disableSemantics_areAllowed() {
        ErrorMonitorProperties properties = new ErrorMonitorProperties();
        properties.getAlert().setGroupWindowSeconds(0);
        properties.getPersist().setSamplePerTypePerMinute(0);
        properties.getRetention().setEventDays(0);
        properties.getRetention().setAlertHistoryDays(0);

        assertThat(validator.validate(properties)).isEmpty();
    }

    @Test
    @DisplayName("Dooray 를 켰는데 webhook-url 이 없으면 위반이다")
    void dooray_enabledWithoutUrl_isInvalid() {
        ErrorMonitorProperties properties = new ErrorMonitorProperties();
        properties.getDooray().setEnabled(true);

        assertThat(invalidPaths(properties)).contains("dooray.webhookUrlConfigured");

        properties.getDooray().setWebhookUrl("https://hook.example/x");
        assertThat(validator.validate(properties)).isEmpty();
    }

    @Test
    @DisplayName("임계값은 전체 값, 이벤트, 카테고리, 기본값 순으로 찾는다")
    void thresholdOf_businessFailure() {
        ErrorMonitorProperties properties = new ErrorMonitorProperties();
        properties.setThresholds(Map.of(
                "BIZ_FAILED", 5L,
                "BIZ_FAILED:LIMIT_INQUIRY_FAILED", 8L,
                "BIZ_FAILED:LIMIT_INQUIRY_FAILED.TOSSBANK", 20L));

        assertThat(properties.thresholdOf(ErrorType.businessFailure(LIMIT_INQUIRY_FAILED, "TOSSBANK"))).isEqualTo(20);
        assertThat(properties.thresholdOf(ErrorType.businessFailure(LIMIT_INQUIRY_FAILED, "KAKAOBANK"))).isEqualTo(8);
        assertThat(properties.thresholdOf(ErrorType.businessFailure(CALLBACK_INVALID, "KAKAOBANK"))).isEqualTo(5);
    }

    @Test
    @DisplayName("활성 카테고리만 처리 대상이다")
    void isCategoryEnabled() {
        ErrorMonitorProperties properties = new ErrorMonitorProperties();
        properties.setEnableCategories(EnumSet.of(ErrorCategory.BIZ_FAILED));

        assertThat(properties.isCategoryEnabled(ErrorType.businessFailure(LIMIT_INQUIRY_FAILED, "X"))).isTrue();
        assertThat(properties.isCategoryEnabled(ErrorType.circuitOpen("x"))).isFalse();
        assertThat(new ErrorMonitorProperties().isCategoryEnabled(ErrorType.circuitOpen("x"))).isTrue();   // 기본은 전부
    }
}
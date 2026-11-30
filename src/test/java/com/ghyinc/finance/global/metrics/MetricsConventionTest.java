package com.ghyinc.finance.global.metrics;

import com.ghyinc.finance.domain.errormonitor.metrics.ErrorMonitorMetrics;
import com.ghyinc.finance.domain.loan.adaptor.dto.LoanLimitAdaptorResponse;
import com.ghyinc.finance.domain.loan.enums.PartnerCode;
import com.ghyinc.finance.domain.loan.readmodel.PollingMetrics;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class MetricsConventionTest {
    private static final String NAME_PATTERN = "^[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*$";
    private static final String TAG_KEY_PATTERN = "^[a-z][a-z0-9_]*$";
    private static final Set<String> FORBIDDEN_TAG_KEYS = Set.of("inquiryNo", "userId", "loReqtNo", "requestId", "traceId");

    private SimpleMeterRegistry registryWithAllMetrics() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        new PollingMetrics(registry);
        new ErrorMonitorMetrics(registry);

        // 지연 등록 지표: 호출해야 미터가 생기므로 result 값(success/fail)을 한 번씩 기록한다
        PartnerSlaMetrics partnerSlaMetrics = new PartnerSlaMetrics(registry);
        partnerSlaMetrics.recordTransmission(LoanLimitAdaptorResponse.success(PartnerCode.TOSS_BANK, 100L));
        partnerSlaMetrics.recordTransmission(LoanLimitAdaptorResponse.fail(PartnerCode.TOSS_BANK, "TIMEOUT", 100L));

        return registry;
    }

    @Test
    @DisplayName("지표 이름과 키는 소문자 규칙을 따르고, 식별자 태크가 없다")
    void namesAndTagKeysFollowConvention() {
        for (Meter meter : registryWithAllMetrics().getMeters()) {
            assertThat(meter.getId().getName()).as("meter name").matches(NAME_PATTERN);
            meter.getId().getTags().forEach(tag -> {
                assertThat(tag.getKey()).as("tag key of " + meter.getId().getName()).matches(TAG_KEY_PATTERN);
                assertThat(FORBIDDEN_TAG_KEYS).doesNotContain(tag.getKey());
            });
        }
    }

    @Test
    @DisplayName("같은 이름의 지표는 타입(카운터/타이머 등)과 태그 키 집합이 같다 - Prometheus 등록 오류 방지")
    void sameNameHasSameTypeAndTagKeys() {
        Map<String, List<Meter>> byName = registryWithAllMetrics().getMeters().stream()
                .collect(Collectors.groupingBy(m -> m.getId().getName()));

        byName.forEach((name, meters) -> {
            assertThat(meters.stream().map(m -> m.getId().getType()).distinct().count())
                    .as("meter types of '" + name + "'").isEqualTo(1);
            assertThat(meters.stream()
                    .map(m -> m.getId().getTags().stream().map(Tag::getKey).collect(Collectors.toSet()))
                    .distinct().count())
                    .as("tag key sets of '" + name + "'").isEqualTo(1);
        });
    }
}
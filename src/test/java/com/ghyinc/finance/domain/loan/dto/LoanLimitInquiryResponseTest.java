package com.ghyinc.finance.domain.loan.dto;

import com.ghyinc.finance.domain.loan.config.InquiryPollingProperties;
import com.ghyinc.finance.domain.loan.entity.LoanLimitInquiry;
import com.ghyinc.finance.domain.loan.fixture.LoanLimitInquiryFixture;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.*;

import static org.assertj.core.api.Assertions.assertThat;

class LoanLimitInquiryResponseTest {

    private static final InquiryPollingProperties PROPS =
            new InquiryPollingProperties(Duration.ofSeconds(60), Duration.ofSeconds(2));

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final Clock CLOCK =
            Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), SEOUL);
    private static final LocalDateTime NOW = LocalDateTime.now(CLOCK);

    private static LoanLimitInquiry inquiry(String no, LocalDateTime createdAt) {
        LoanLimitInquiry inquiry = LoanLimitInquiryFixture.builder().inquiryNo(no).build();
        ReflectionTestUtils.setField(inquiry, "createdAt", createdAt);   // @CreatedDate 는 영속화 시점에만 채워진다
        return inquiry;
    }

    @Test
    @DisplayName("방금 생성된 건 - remainingMs 는 0 초과이고 clientWaitLimit 이하, success=true, 폴링 간격은 설정값")
    void freshInquiry_remainingWithinLimit() {
        LoanLimitInquiryResponse r = LoanLimitInquiryResponse.from(inquiry("LL_1", NOW), PROPS, CLOCK);

        assertThat(r.inquiryNo()).isEqualTo("LL_1");
        assertThat(r.success()).isTrue();
        assertThat(r.remainingMs()).isBetween(1L, 60_000L);
        assertThat(r.pollIntervalMs()).isEqualTo(2_000L);
    }

    @Test
    @DisplayName("생성 후 20초 경과 - remainingMs 는 약 40초")
    void partiallyElapsed_remainingShrinks() {
        LoanLimitInquiryResponse r = LoanLimitInquiryResponse.from(
                inquiry("LL_1", NOW.minusSeconds(20)), PROPS, CLOCK);

        assertThat(r.remainingMs()).isEqualTo(40_000L);
    }

    @Test
    @DisplayName("마감 직전(59초 경과) - remainingMs는 1초")
    void justBeforeDeadline_remainingOneSecond() {
        LoanLimitInquiryResponse response = LoanLimitInquiryResponse.from(
                inquiry("LL_1", NOW.minusSeconds(59)), PROPS, CLOCK
        );

        assertThat(response.remainingMs()).isEqualTo(1_000L);
    }

    @Test
    @DisplayName("마감 정각(60초 경과) - remainingMs는 0")
    void exactlyAtDeadline_isZero() {
        LoanLimitInquiryResponse response = LoanLimitInquiryResponse.from(
                inquiry("LL_1", NOW.minusSeconds(60)), PROPS, CLOCK
        );

        assertThat(response.remainingMs()).isZero();
    }

    @Test
    @DisplayName("마감이 이미 지난 건(60초 초과) - remainingMs 는 음수가 아니라 0")
    void pastDeadline_clampedToZero() {
        LoanLimitInquiryResponse r = LoanLimitInquiryResponse.from(
                inquiry("LL_1", NOW.minusSeconds(61)), PROPS, CLOCK);

        assertThat(r.remainingMs()).isZero();
    }

    @Test
    @DisplayName("마감이 한참 지난 건(1일 전) - 여전히 0 이고 음수로 내려가지 않는다")
    void farPastDeadline_neverNegative() {
        LoanLimitInquiryResponse r = LoanLimitInquiryResponse.from(
                inquiry("LL_1", NOW.minusDays(1)), PROPS, CLOCK);

        assertThat(r.remainingMs()).isZero();
        assertThat(r.deadlineAtEpochMs()).isEqualTo(CLOCK.millis() - 24 * 3600_000L + 60_000L);
    }

    @Test
    @DisplayName("createdAt 이 null 이면(영속화 전) Clock의 현재 시각 기준으로 계산한다")
    void nullCreatedAt_fallsBackToNow() {
        LoanLimitInquiryResponse r = LoanLimitInquiryResponse.from(inquiry("LL_1", null), PROPS, CLOCK);

        assertThat(r.remainingMs()).isEqualTo(60_000L);
        assertThat(r.deadlineAtEpochMs()).isEqualTo(CLOCK.millis() + 60_000L);
    }

    @Test
    @DisplayName("deadlineAtEpochMs 는 createdAt + clientWaitLimit 을 Clock의 시간대로 해석한 epoch ms 이다")
    void deadlineEpoch_isCreatedAtPlusLimit() {
        LocalDateTime createdAt = LocalDateTime.of(2026, 1, 1, 12, 0, 0);
        long expected = createdAt.plusSeconds(60).atZone(SEOUL).toInstant().toEpochMilli();

        LoanLimitInquiryResponse r = LoanLimitInquiryResponse.from(inquiry("LL_1", createdAt), PROPS, CLOCK);

        assertThat(r.deadlineAtEpochMs()).isEqualTo(expected);
    }

    @Test
    @DisplayName("Clock 시간대가 다르면(TUC) 같은 LocalDateTime도 다른 epoch로 해석되지만, 같은 시계 기준이면 남은 시간은 동일하다")
    void differentZone_sameRemaining() {
        Clock utc = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);
        LocalDateTime createdAtUtc = LocalDateTime.now(utc).minusSeconds(20);   // 2025-12-31T23:59:40

        LoanLimitInquiryResponse response = LoanLimitInquiryResponse.from(inquiry("LL_1", createdAtUtc), PROPS, utc);

        assertThat(response.remainingMs()).isEqualTo(40_000L);
    }

    @Test
    @DisplayName("설정값이 반영된다 - clientWaitLimit 10초 / pollInterval 500ms")
    void customProperties_areApplied() {
        InquiryPollingProperties custom = new InquiryPollingProperties(Duration.ofSeconds(10), Duration.ofMillis(500));

        LoanLimitInquiryResponse r = LoanLimitInquiryResponse.from(inquiry("LL_1", NOW), custom, CLOCK);

        assertThat(r.remainingMs()).isEqualTo(10_000L);
        assertThat(r.pollIntervalMs()).isEqualTo(500L);
    }
}

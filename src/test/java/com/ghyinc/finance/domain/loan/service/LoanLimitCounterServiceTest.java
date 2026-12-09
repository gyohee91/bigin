package com.ghyinc.finance.domain.loan.service;

import com.ghyinc.finance.domain.loan.repository.LoanLimitProductResultRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;

@ExtendWith(MockitoExtension.class)
class LoanLimitCounterServiceTest {

    private LoanLimitCounterService loanLimitCounterService;

    @Mock
    private LoanLimitProductResultRepository loanLimitProductResultRepository;

    private static final Clock CLOCK =
            Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneId.of("Asia/Seoul"));

    @BeforeEach
    void setUp() {
        loanLimitCounterService = new LoanLimitCounterService(loanLimitProductResultRepository, CLOCK);
    }

    @Test
    @DisplayName("repository의 원자적 UPDATE 결과를 그대로 위임/반환한다")
    void incrementSuccessCount_delegatesToRepository() {
        // given
        given(loanLimitProductResultRepository.incrementSuccessProductCount(eq("LR20260410AAA"), eq("P060100206"), any(LocalDateTime.class)))
                .willReturn(1);

        // when
        int updated = loanLimitCounterService.incrementSuccessCount("LR20260410AAA", "P060100206");

        // then
        assertThat(updated).isEqualTo(1);
        then(loanLimitProductResultRepository).should().incrementSuccessProductCount(eq("LR20260410AAA"), eq("P060100206"), any(LocalDateTime.class));
    }
}

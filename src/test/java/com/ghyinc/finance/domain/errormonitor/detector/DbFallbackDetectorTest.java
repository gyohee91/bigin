package com.ghyinc.finance.domain.errormonitor.detector;

import com.ghyinc.finance.domain.errormonitor.config.ErrorMonitorProperties;
import com.ghyinc.finance.domain.errormonitor.enums.DetectedBy;
import com.ghyinc.finance.domain.errormonitor.repository.ErrorEventRepository;
import com.ghyinc.finance.domain.errormonitor.detector.DetectionResult.Decision;
import com.ghyinc.finance.domain.errormonitor.support.ErrorMonitorTime;
import com.ghyinc.finance.domain.errormonitor.support.ErrorType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class DbFallbackDetectorTest {
    static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");
    static final String ERROR_TYPE = "HTTP_5XX:NullPointerException";
    static final ErrorType ET = ErrorType.of(ERROR_TYPE);

    @Mock
    ErrorEventRepository errorEventRepository;

    ErrorMonitorProperties properties = new ErrorMonitorProperties();
    DbFallbackDetector dbFallbackDetector;

    @BeforeEach
    void setUp() {
        properties.setWindowSeconds(60);
        properties.setDefaultThreshold(5);
        properties.setCooldownSeconds(300);
        properties.setFallbackQueryIntervalSeconds(10);
        dbFallbackDetector = new DbFallbackDetector(errorEventRepository, properties);
    }

    private void givenDbCount(long count) {
        when(errorEventRepository.countByErrorTypeAndOccurredAtGreaterThanEqual(anyString(), any(LocalDateTime.class)))
                .thenReturn(count);
    }

    @Test
    @DisplayName("임계값 1인 타입은 DB에 아직 없는 첫 이벤트에서도 바로 FIRED 된다")
    void firstEvent_isCounted() {
        properties.getThresholds().put("CB_OPEN", 1L);
        givenDbCount(0);

        DetectionResult result = dbFallbackDetector.detect(ErrorType.of("CB_OPEN:KAKAO_BANK"), NOW);

        assertThat(result.fired()).isTrue();
        assertThat(result.estimatedCount()).isEqualTo(1);
        assertThat(result.threshold()).isEqualTo(1);
        assertThat(result.detectedBy()).isEqualTo(DetectedBy.DB_FALLBACK);
    }

    @Test
    @DisplayName("FIRED 결과에는 쿨다운 토큰이 실린다 (발송 실패 시 해제 가능)")
    void fired_carriesCooldownToken() {
        properties.setDefaultThreshold(1);
        givenDbCount(0);

        DetectionResult fired = dbFallbackDetector.detect(ET, NOW);

        assertThat(fired.fired()).isTrue();
        assertThat(fired.cooldownToken()).isNotBlank();
    }

    @Test
    @DisplayName("추정 건수 = 스냅샷 DB 건수 + 이후 관측 건수 (캐시 주기 안의 급증이 반영된다)")
    void estimate_isDbCountPlusObserved() {
        givenDbCount(3);

        DetectionResult first = dbFallbackDetector.detect(ET, NOW);
        DetectionResult second = dbFallbackDetector.detect(ET, NOW);
        DetectionResult third = dbFallbackDetector.detect(ET, NOW);

        assertThat(first.decision()).isEqualTo(Decision.NORMAL);
        assertThat(first.estimatedCount()).isEqualTo(4);
        assertThat(second.decision()).isEqualTo(Decision.FIRED);
        assertThat(second.estimatedCount()).isEqualTo(5);
        assertThat(third.decision()).isEqualTo(Decision.SUPPRESSED);
        assertThat(third.cooldownToken()).isNull();
    }

    @Test
    @DisplayName("같은 errorType은 캐시 주기 안에서 DB 를 한 번만 조회한다")
    void queriesOncePerInterval() {
        givenDbCount(0);
        properties.setDefaultThreshold(1000);

        for (int i = 0; i < 20; i++)
            dbFallbackDetector.detect(ET, NOW);

        verify(errorEventRepository, times(1)).countByErrorTypeAndOccurredAtGreaterThanEqual(eq(ERROR_TYPE), any());
    }

    @Test
    @DisplayName("errorType이 다르면 각각 조회한다")
    void queriesPerErrorType() {
        givenDbCount(0);
        properties.setDefaultThreshold(1000);

        dbFallbackDetector.detect(ErrorType.of("HTTP_5XX:A"), NOW);
        dbFallbackDetector.detect(ErrorType.of("HTTP_5XX:B"), NOW);
        dbFallbackDetector.detect(ErrorType.of("HTTP_5XX:A"), NOW);

        verify(errorEventRepository, times(1)).countByErrorTypeAndOccurredAtGreaterThanEqual(eq("HTTP_5XX:A"), any());
        verify(errorEventRepository, times(1)).countByErrorTypeAndOccurredAtGreaterThanEqual(eq("HTTP_5XX:B"), any());
    }

    @Test
    @DisplayName("집계 구간은 occurredAt - windowSeconds 부터다")
    void queriesWindowStart() {
        givenDbCount(0);

        dbFallbackDetector.detect(ET, NOW);

        ArgumentCaptor<LocalDateTime> from = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(errorEventRepository).countByErrorTypeAndOccurredAtGreaterThanEqual(eq(ERROR_TYPE), from.capture());
        assertThat(from.getValue())
                .isEqualTo(ErrorMonitorTime.toLocal(NOW.minusSeconds(60)));
    }

    @Test
    @DisplayName("캐시 주기가 지나면 다시 조회한다")
    void requeriesAfterInterval() throws InterruptedException {
        properties.setFallbackQueryIntervalSeconds(1);
        properties.setDefaultThreshold(1000);
        dbFallbackDetector = new DbFallbackDetector(errorEventRepository, properties);
        givenDbCount(0);

        dbFallbackDetector.detect(ET, NOW);
        Thread.sleep(1_200);
        dbFallbackDetector.detect(ET, NOW);

        verify(errorEventRepository, times(2)).countByErrorTypeAndOccurredAtGreaterThanEqual(eq(ERROR_TYPE), any());
    }

    @Test
    @DisplayName("DB 조회가 실패해도 예외 없이 관측 건수로 판단하고, 같은 주기 안에는 재조회하지 않는다")
    void dbFailure_fallsBackToObservedCount() {
        properties.setDefaultThreshold(3);
        when(errorEventRepository.countByErrorTypeAndOccurredAtGreaterThanEqual(anyString(), any(LocalDateTime.class)))
                .thenThrow(new RuntimeException("db down"));

        assertThatCode(() -> dbFallbackDetector.detect(ET, NOW)).doesNotThrowAnyException();
        DetectionResult second = dbFallbackDetector.detect(ET, NOW);
        DetectionResult third = dbFallbackDetector.detect(ET, NOW);

        assertThat(second.decision()).isEqualTo(Decision.NORMAL);
        assertThat(second.estimatedCount()).isEqualTo(2);
        assertThat(third.fired()).isTrue();
        assertThat(third.estimatedCount()).isEqualTo(3);
        verify(errorEventRepository, times(1)).countByErrorTypeAndOccurredAtGreaterThanEqual(eq(ERROR_TYPE), any());
    }

    @Test
    @DisplayName("본인 토큰으로 쿨다운을 해제하면 다음 이벤트가 다시 FIRED 된다")
    void releaseWithOwnToken_allowsNextFire() {
        properties.setDefaultThreshold(1);
        givenDbCount(0);
        DetectionResult fired = dbFallbackDetector.detect(ET, NOW);

        dbFallbackDetector.releaseCooldown(ET, fired.cooldownToken());

        assertThat(dbFallbackDetector.detect(ET, NOW).fired()).isTrue();
    }

    @Test
    @DisplayName("다른 토큰으로는 쿨다운이 해제되지 않는다")
    void releaseWithWrongToken_keepsCooldown() {
        properties.setDefaultThreshold(1);
        givenDbCount(0);
        dbFallbackDetector.detect(ET, NOW);

        dbFallbackDetector.releaseCooldown(ET, "someone-else");

        assertThat(dbFallbackDetector.detect(ET, NOW).suppressed()).isTrue();
    }

    @Test
    @DisplayName("쿨다운이 끝나면 다시 FIRED 된다")
    void afterCooldownExpires_firesAgain() throws InterruptedException {
        properties.setDefaultThreshold(1);
        properties.setCooldownSeconds(1);
        dbFallbackDetector = new DbFallbackDetector(errorEventRepository, properties);
        givenDbCount(0);
        dbFallbackDetector.detect(ET, NOW);
        assertThat(dbFallbackDetector.detect(ET, NOW).suppressed()).isTrue();

        Thread.sleep(1_200);

        assertThat(dbFallbackDetector.detect(ET, NOW).fired()).isTrue();
    }
}
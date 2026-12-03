package com.ghyinc.finance.domain.errormonitor.alert;

import com.ghyinc.finance.domain.errormonitor.detector.ErrorSpikeDetectionService;
import com.ghyinc.finance.domain.errormonitor.entity.ErrorAlertHistory;
import com.ghyinc.finance.domain.errormonitor.enums.AlertStatus;
import com.ghyinc.finance.domain.errormonitor.metrics.ErrorMonitorMetrics;
import com.ghyinc.finance.domain.errormonitor.repository.ErrorAlertHistoryRepository;
import com.ghyinc.finance.domain.errormonitor.support.ErrorTypes;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.retry.annotation.Backoff;
import org.springframework.retry.annotation.Recover;
import org.springframework.retry.annotation.Retryable;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * 반드시 ErrorEventProcessor(다른 Bean)에서 프록시를 통해 호출해야 @Retryable이 적용되며,
 * alertExecutor 스레드 안에서 호출된다
 * (LoanLimitCounterService의 self-invocation 주의사항과 동일).
 *
 * <p>cooldown은 감지 시점에 이미 잡혀있다. 발송이 최종 실패였는데, cooldown을 그대로 두면
 * cooldown 동안 아무도 알림을 못 받으므로 @Recover에서 본인의 토큰을 cooldown을 해제해
 * 다음 에러 이벤트가 다시 발송을 시도할 수 있게 된다.</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ErrorAlertService {
    private final AlertSender sender;
    private final ErrorAlertHistoryRepository errorAlertHistoryRepository;
    private final ErrorSpikeDetectionService detectionService;
    private final ErrorMonitorMetrics metrics;
    private final Clock clock;

    @Retryable(
            retryFor = Exception.class,
            exceptionExpression = "#{#root instanceof T(com.ghyinc.finance.domain.errormonitor.alert.AlertSendException) and retryable}",
            maxAttempts = 3,
            backoff = @Backoff(delayExpression = "${error-monitor.alert.retry-delay-ms:1000}", multiplier = 2.0)
    )
    public void send(AlertMessage message) {
        sender.send(message);

        Instant now = clock.instant();
        // 감지 지연 매트릭은 알림 1건당 1회 (요약이면 가장 이른 발생 시각 기준 = 묶기로 늘어난 지연 포함)
        Duration latency = Duration.between(message.occurredAt(), now);
        metrics.alertSent(ErrorTypes.categoryOf(message.errorType()), latency);
        // 이력 저장 실패가 AlertSendException 외 예외로 새어 나가면 재시도 대상은 아니지만,
        // 의미상 발송은 성공했으므로 반드시 여기서 삼킨다
        this.saveHistories(message.members(), AlertStatus.SENT, now, null);
    }

    @Recover
    public void recover(Exception e, AlertMessage message) {
        // 스택 트레이스에는 원인 예외(웹훅 URL 포함 가능)가 들어가므로 e를 로그에 넘기지 않는다.
        String reason = e instanceof AlertSendException ? e.getMessage() : e.getClass().getSimpleName();
        log.error("[ErrorMonitor] 알림 발송 최종 실패 - cooldown 해제. errorType={}, reason={}", message.errorType(), reason);
        metrics.alertFailed(ErrorTypes.categoryOf(message.errorType()));
        // 이력에 안 남는 상한 초과 항목도 쿨다운은 풀어야 한다 (안 풀면 쿨다운 동안 알림을 못 받는다)
        message.releasableDetections().forEach(detectionService::releaseCooldown);
        this.saveHistories(message.members(), AlertStatus.FAILED, null, reason);
    }

    /**
     * 맴버 전체를 한 번의 saveAll(= 한 트랜잭션)로 저장한다. 저장 실패는 삼킨다 (이력은 부가 정보).
     *
     * @param sentAt    발송 성공 시각. 있으면 맴버별 감지 지연(ms)을 기록하고, 없으면(실패) null로 둔다.
     */
    private void saveHistories(List<SingleAlert> members, AlertStatus status, Instant sentAt, String failReason) {
        try {
            String reason = (failReason == null) ? null : failReason.substring(0, Math.min(failReason.length(), 500));
            List<ErrorAlertHistory> histories = members.stream()
                    .map(member -> ErrorAlertHistory.builder()
                            .errorType(member.errorType())
                            .windowCount(member.detection().estimatedCount())
                            .threshold(member.detection().threshold())
                            .detectedBy(member.detection().detectedBy())
                            .status(status)
                            .detectionLatencyMs(sentAt == null ? null : Duration.between(member.occurredAt(), sentAt).toMillis())
                            .failReason(reason)
                            .build())
                    .toList();
            errorAlertHistoryRepository.saveAll(histories);
        } catch (Exception e) {
            log.warn("[ErrorMonitor] 알림 이력 저장 실패. errorType={}, status={}, 건수={}",
                    members.get(0).errorType(), status, members.size(), e);
        }
    }
}

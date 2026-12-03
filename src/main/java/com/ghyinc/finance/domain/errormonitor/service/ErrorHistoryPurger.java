package com.ghyinc.finance.domain.errormonitor.service;

import com.ghyinc.finance.domain.errormonitor.config.ErrorMonitorProperties;
import com.ghyinc.finance.domain.errormonitor.metrics.ErrorMonitorMetrics;
import com.ghyinc.finance.domain.errormonitor.repository.ErrorAlertHistoryRepository;
import com.ghyinc.finance.domain.errormonitor.repository.ErrorEventRepository;
import com.ghyinc.finance.domain.errormonitor.support.ErrorMonitorTime;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.*;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * 보존 기간이 지난 에러 이력을 배치로 지운다.
 *
 * <p>이 메서드는 의도적으로 @Transactional이 아니다. 배치마다(deleteAllByIdInBatch) 별도 트랜잭션으로 커밋해서
 * 긴 락/undo를 만들지 않는다. 중간에 실패해도 이미 지운 배치는 유지되고 다음 실행이 이어서 지운다.</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ErrorHistoryPurger {
    private final ErrorEventRepository errorEventRepository;
    private final ErrorAlertHistoryRepository errorAlertHistoryRepository;
    private final ErrorMonitorProperties properties;
    private final ErrorMonitorMetrics metrics;
    private final Clock clock;

    public record PurgeResult(int events, int alertHistories) {}

    @Scheduled(cron = "${error-monitor.retention.cron:0 30 3 * * *}", zone = ErrorMonitorTime.ZONE_ID)
    @SchedulerLock(name = "ErrorHistoryPurger_purge", lockAtLeastFor = "1m", lockAtMostFor = "30m")
    public void purgeScheduled() {
        if (!properties.getRetention().isEnabled()) return;
        PurgeResult purgeResult = this.purge(clock.instant());
        log.info("[ErrorMonitor] 이력 보존 정리 완료. error_event={}건, error_alert_history={}건",
                purgeResult.events(), purgeResult.alertHistories());
    }

    PurgeResult purge(Instant now) {
        ErrorMonitorProperties.Retention retention = properties.getRetention();

        int events = 0;
        if (retention.getEventDays() > 0) {
            LocalDateTime cutoff = cutoff(now, retention.getEventDays());
            events = this.purgeTable("event",
                    pageable -> errorEventRepository.findIdsOccurredBefore(cutoff, pageable),
                    errorEventRepository::deleteAllByIdInBatch);
        }

        int histories = 0;
        if (retention.getAlertHistoryDays() > 0) {
            LocalDateTime cutoff = cutoff(now, retention.getAlertHistoryDays());
            histories = this.purgeTable("alert_history",
                    pageable -> errorAlertHistoryRepository.findIdsCreatedBefore(cutoff, pageable),
                    errorAlertHistoryRepository::deleteAllByIdInBatch);
        }
        return new PurgeResult(events, histories);
    }

    private int purgeTable(String table, Function<Pageable, List<Long>> finder, Consumer<List<Long>> deletor) {
        ErrorMonitorProperties.Retention retention = properties.getRetention();
        int batchSize = Math.max(1, retention.getBatchSize());
        int maxBatches = Math.max(1, retention.getMaxBatchesPerRun());
        int total = 0;
        try {
            for (int i = 0; i < maxBatches; i++) {
                List<Long> ids = finder.apply(PageRequest.of(0, batchSize));
                if (ids.isEmpty())  break;

                deletor.accept(ids);
                total += ids.size();
                if (ids.size() < batchSize) break;
            }
        } catch (Exception e) {
            // 한 테이블이 실패해도 다른 테이블 정리는 계속 한다. 이미 지운 배치는 유지되고 다음 실행이 이어서 지운다
            log.error("[ErrorMonitor] 이력 보존 정리 실패. table={}, 지금까지 삭제 {}건", table, total, e);
        }
        if (total > 0) {
            metrics.retentionDeleted(table, total);
        }
        return total;
    }

    /**
     * 이력 시각(LocalDateTime)과 같은 기준(ErrorMonitorTime.ZONE)으로 만든 컷오프
     */
    private static LocalDateTime cutoff(Instant now, int days) {
        return ErrorMonitorTime.toLocal(now.minus(Duration.ofDays(days)));
    }
}

package com.ghyinc.finance.domain.errormonitor.alert;

import com.ghyinc.finance.domain.errormonitor.support.ErrorTypes;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.stream.Collectors;

/**
 * 로컬/Dooray 미설정 환경용
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "error-monitor.dooray", name = "enabled", havingValue = "false", matchIfMissing = true)
public class LogAlertSender implements AlertSender {
    @Override
    public void send(AlertMessage message) throws AlertSendException {
        if (message instanceof GroupAlert group) {
            String items = group.members().stream()
                    .map(m -> m.errorType() + "(" + m.detection().estimatedCount() + ")")
                    .collect(Collectors.joining(", "));
            log.error("[ErrorMonitor][ALERT] 에러 급증 감지(묶음). category={}, 항목={}개(+{}개 생략), 목록={}",
                    ErrorTypes.categoryOf(message.errorType()), message.members().size(),
                    group.omittedCount(), items);
            return;
        }
        log.error("[ErrorMonitor][ALERT] 에러 급증 감지. errorType={}, count={}/{}s, threshold={}, by={}",
                message.errorType(), message.detection().estimatedCount(), message.windowSeconds(),
                message.detection().threshold(), message.detection().detectedBy());
    }
}

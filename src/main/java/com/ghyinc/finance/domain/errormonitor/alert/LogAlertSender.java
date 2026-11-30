package com.ghyinc.finance.domain.errormonitor.alert;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 로컬/Dooray 미설정 환경용
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "error-monitor.dooray", name = "enabled", havingValue = "false", matchIfMissing = true)
public class LogAlertSender implements AlertSender {
    @Override
    public void send(AlertMessage message) throws AlertSendException {
        log.error("[ErrorMonitor][ALERT] 에러 급증 감지. errorType={}, count={}/{}s, threshold={}, by={}",
                message.errorType(), message.detection().estimatedCount(), message.windowSeconds(),
                message.detection().threshold(), message.detection().detectedBy());
    }
}

package com.ghyinc.finance.domain.errormonitor.alert;

/**
 * 재시도해도 결과가 같은 발송 실패 (잘못된 웹훅 URL, 권한 오류 등 4xx).
 * AlertSendException의 하위 타입이라 @Recover 경로는 동일하게 탄다.
 */
public class AlertPermanentFailureException extends AlertSendException {
    public AlertPermanentFailureException(String message, Throwable cause) {
        super(message, cause);
    }

    @Override
    public boolean isRetryable() {
        return false;
    }
}

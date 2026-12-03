package com.ghyinc.finance.domain.errormonitor.alert;

public class AlertSendException extends RuntimeException{

    public AlertSendException(String message, Throwable cause) {
        super(message, cause);
    }

    /**
     * 재시도해도 결과가 달라지지 않는 실패(4xx 등)면 false, @Retryable의 exceptionExpression 이 읽는다.
     * @return
     */
    public boolean isRetryable() {
        return true;
    }
}

package com.ghyinc.finance.domain.errormonitor.alert;

public class AlertSendException extends RuntimeException{

    public AlertSendException(String message, Throwable cause) {
        super(message, cause);
    }
}

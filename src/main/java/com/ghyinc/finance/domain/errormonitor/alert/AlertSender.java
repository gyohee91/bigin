package com.ghyinc.finance.domain.errormonitor.alert;

public interface AlertSender {
    void send(AlertMessage message) throws AlertSendException;
}

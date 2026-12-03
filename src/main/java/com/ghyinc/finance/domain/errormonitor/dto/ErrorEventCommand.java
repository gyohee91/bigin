package com.ghyinc.finance.domain.errormonitor.dto;

import com.ghyinc.finance.domain.errormonitor.enums.ErrorSource;
import com.ghyinc.finance.domain.errormonitor.support.ErrorType;
import com.ghyinc.finance.global.common.LoggingConstants;
import lombok.Builder;
import org.slf4j.MDC;

import java.time.Clock;
import java.time.Instant;

@Builder
public record ErrorEventCommand(
        ErrorType errorType,
        ErrorSource source,
        Integer httpStatus,
        String path,
        String message,
        String requestId,
        Instant occurredAt
) {
    public static ErrorEventCommand of(Clock clock, ErrorType errorType, ErrorSource source, Integer httpStatus, String path, String message) {
        return ErrorEventCommand.builder()
                .errorType(errorType)
                .source(source)
                .httpStatus(httpStatus)
                .path(path)
                .message(message)
                .requestId(MDC.get(LoggingConstants.REQUEST_ID_KEY))
                .occurredAt(clock.instant())
                .build();
    }

    public static ErrorEventCommand of(ErrorType errorType, ErrorSource source, Integer httpStatus, String path, String message) {
        return of(Clock.systemUTC(), errorType, source, httpStatus, path, message);
    }
}

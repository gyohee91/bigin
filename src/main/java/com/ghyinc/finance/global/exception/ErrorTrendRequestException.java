package com.ghyinc.finance.global.exception;

/**
 * GET /errors/trend의 구간/버킷 파라미터가 허용 범위를 벗어난 경우 (400)
 */
public class ErrorTrendRequestException extends RuntimeException {
    public ErrorTrendRequestException(String message) {
        super(message);
    }
}

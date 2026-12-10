package com.ghyinc.finance.domain.errormonitor.support;

import com.ghyinc.finance.domain.errormonitor.enums.ErrorCategory;
import com.ghyinc.finance.domain.loan.enums.BusinessFailureType;

import java.util.regex.Pattern;

/**
 * errorType = "카테고리:상세" 형태의 값 객체. 생성(정규화)과 파싱 규칙이 모두 여기에만 있다.
 * Redis 키/메트릭 태그/DB 인덱스에 모두 쓰이므로 카디널리티가 폭발하지 않도록 message는 절대 넣지 않는다.
 */
public record ErrorType(String value) {
    private static final Pattern UNSAFE = Pattern.compile("[^A-Za-z0-9_.\\-]");
    private static final int MAX_DETAIL_LENGTH = 80;

    public ErrorType {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("errorType 은 비어 있을 수 없습니다.");
        }
    }

    /** 이미 만들어진 errorType 문자열을 감싼다 (DB/Redis/메시지에서 읽은 값) */
    public static ErrorType of(String value) {
        return new ErrorType(value);
    }

    public static ErrorType serverError(Throwable e) {
        String name = e.getClass().getSimpleName();
        return new ErrorType("HTTP_5XX:" + sanitize(name.isBlank() ? e.getClass().getName() : name));
    }

    public static ErrorType circuitOpen(String circuitBreakerName) {
        return new ErrorType("CB_OPEN:" + sanitize(circuitBreakerName));
    }

    public static ErrorType retryExhausted(String retryName) {
        return new ErrorType("RETRY_EXHAUSTED:" + sanitize(retryName));
    }

    public static ErrorType dlq(String topic) {
        return new ErrorType("DLQ:" + sanitize(topic));
    }

    public static ErrorType client(String errorCode) {
        return new ErrorType("CLIENT:" + sanitize(errorCode));
    }

    public static ErrorType jobFailed(String jobName) {
        return new ErrorType("JOB_FAILED: " + sanitize(jobName));
    }

    public static ErrorType businessFailure(BusinessFailureType event, String key) {
        return new ErrorType("BIZ_FAILED:" + event.name() + "." + sanitize(key));
    }

    /** ':' 앞의 접두사. ':' 가 없으면 전체 */
    public String category() {
        int idx = value.indexOf(':');
        return idx < 0 ? value : value.substring(0, idx);
    }

    /** 지표 태그용. 알 수 없는 접두사는 OTHER 로 모인다 */
    public ErrorCategory errorCategory() {
        return ErrorCategory.of(category());
    }

    private static String sanitize(String raw) {
        if (raw == null || raw.isBlank()) {
            return "UNKNOWN";
        }
        String s = UNSAFE.matcher(raw).replaceAll("_");
        return s.length() > MAX_DETAIL_LENGTH ? s.substring(0, MAX_DETAIL_LENGTH) : s;
    }

    @Override
    public String toString() {
        return value;
    }
}

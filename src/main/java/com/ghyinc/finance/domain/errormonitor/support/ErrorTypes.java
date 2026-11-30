package com.ghyinc.finance.domain.errormonitor.support;

import java.util.regex.Pattern;

/**
 * errorType = "카테고리:상세" 형태로 정규화한다.
 * - Redis 키/메트릭 태그/DB 인덱스에 모두 쓰이므로 카디널리티가 폭발하지 않도록 message는 절대 넣지 않는다.
 * -
 */
public final class ErrorTypes {
    private static final Pattern UNSAFE = Pattern.compile("[^A-Za-z0-9_.\\-]");
    private static final int MAX_DETAIL_LENGTH = 80;

    public static String serverError(Throwable e) {
        String name = e.getClass().getSimpleName();
        return "HTTP_5XX:" + sanitize(name.isBlank() ? e.getClass().getName() : name);
    }

    public static String circuitOpen(String circuitBreakerName) {
        return "CB_OPEN:" + sanitize(circuitBreakerName);
    }

    public static String retryExhausted(String retryName) {
        return "RETRY_EXHAUSTED:" + sanitize(retryName);
    }

    public static String dlq(String topic) {
        return "DLQ:" + sanitize(topic);
    }

    public static String client(String errorCode) {
        return "CLIENT:" + sanitize(errorCode);
    }

    public static String categoryOf(String errorType) {
        int idx = errorType.indexOf(':');
        return idx < 0 ? errorType : errorType.substring(0, idx);
    }

    private static String sanitize(String raw) {
        if(raw == null || raw.isBlank())
            return "UNKNOWN";
        String s = UNSAFE.matcher(raw).replaceAll("_");
        return s.length() > MAX_DETAIL_LENGTH ? s.substring(0, MAX_DETAIL_LENGTH) : s;
    }
}

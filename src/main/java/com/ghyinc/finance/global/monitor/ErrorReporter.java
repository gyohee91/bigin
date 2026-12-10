package com.ghyinc.finance.global.monitor;

import com.ghyinc.finance.domain.loan.enums.BusinessFailureType;

/**
 * 에러 모니터링으로 에러를 보고하는 포트. 호출하는 쪽은 이 인터페이스만 안다.
 *
 * <p>계약: 구현체는 어떤 경우에도 예외를 호출부로 던지지 않고(모니터링 때문에 본 처리가 실패하면 안 된다),
 * 호출 스레드를 막지 않아야 한다 (제출만 하고 즉시 반환)</p>
 */
public interface ErrorReporter {
    /** 5xx 응답. path는 쿼리스트링을 제외한 요청 URI */
    void recordServerError(Throwable e, int httpStatus, String path);

    void recordCircuitOpen(String circuitBreakerName);

    /** last는 null일 수 있다 */
    void recordRetryExhausted(String retryName, Throwable last);

    void recordDlq(String dlqTopic, String exceptionClass, String exceptionMessage);

    void recordClient(String errorCode, String message, String path);

    /** 배치/스케줄 작업 실패. cause는 null 일 수 있다 */
    void recordJobFailure(String jobName, Throwable cause);

    /**
     * 비즈니스 실패 이벤트. key는 제휴사 코드처럼 종류가 고정된 값이어야 한다
     * (사용자나 건별 ID를 넣으면 Redis 키와 메트릭 카디널리티가 폭발한다). message에도 개인정보를 넣지 않는다.
     */
    void recordBusinessFailure(BusinessFailureType event, String key, String message);
}

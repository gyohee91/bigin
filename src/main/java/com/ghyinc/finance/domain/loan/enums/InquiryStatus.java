package com.ghyinc.finance.domain.loan.enums;

/**
 * 한도조회 진행 상태.
 *
 * <pre>
 * ACCEPTED → PENDING → IN_PROGRESS → SUCCESS | PARTIAL_SUCCESS | FAILED
 *   (Redis 락 경로는 ACCEPTED 없이 PENDING 부터 시작, 어느 단계에서든 오류 시 FAILED)
 * </pre>
 *
 * FAILED 가 되면 {@code dedup_key} 가 해제되어 당일 재조회가 가능하다.
 */
public enum InquiryStatus {
    /** DB 선점 완료, 아직 외부 조회·검증 전. Redis 장애 시 2차 경로에서만 존재하는 중간 상태 */
    ACCEPTED,
    /** 접수 완료, 금융사 전송 시작 전 (이벤트 처리 대기) */
    PENDING,
    /** 모든 금융사 결과 정상 */
    SUCCESS,
    /** 선저장 완료, 금융사 팬아웃·콜백 수신 중 */
    IN_PROGRESS,
    /** 일부 금융사만 성공 */
    PARTIAL_SUCCESS,
    /** 실패 (종료 상태, 당일 재조회 허용) */
    FAILED;

    public boolean isTerminal() {
        return this == SUCCESS || this == PARTIAL_SUCCESS || this == FAILED;
    }

    /**
     * 알 수 없거나 비어 있으면 null (폴링 응답 판별용: null이면 종료 상태를 보지 않는다)
     */
    public static InquiryStatus parseOrNull(String value) {
        if (value == null || value.isBlank())   return null;
        try {
            return valueOf(value.trim());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public boolean canTransitTo(InquiryStatus next) {
        return switch (this) {
            case ACCEPTED -> next == PENDING || next == FAILED;
            case PENDING -> next == IN_PROGRESS || next == FAILED;
            case IN_PROGRESS -> next == SUCCESS || next == PARTIAL_SUCCESS || next == FAILED;
            case SUCCESS, PARTIAL_SUCCESS, FAILED -> false;     // 종료 상태
        };
    }
}

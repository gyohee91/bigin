package com.ghyinc.finance.global.exception;

/**
 * 조회 가능한 금융사가 없는 경우. 외부 데이터 실패 사유 등을 메시지에 덧불일 수 있다.
 */
public class NoAvailablePartnerException extends InquiryRequestException {
    public NoAvailablePartnerException() {
        super("현재 조회 가능한 금융사가 없습니다");
    }

    public NoAvailablePartnerException(String message) {
        super(message);
    }
}

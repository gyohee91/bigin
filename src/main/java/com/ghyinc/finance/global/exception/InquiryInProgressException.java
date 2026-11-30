package com.ghyinc.finance.global.exception;

/**
 * 같은 사용자/유형의 요청이 이미 처리 중인 경우(분산 락 획득 실패)
 */
public class InquiryInProgressException extends InquiryRequestException {
    public InquiryInProgressException() {
        super("요청이 처리 중입니다. 잠시 후 다시 시도해 주세요.");
    }
}

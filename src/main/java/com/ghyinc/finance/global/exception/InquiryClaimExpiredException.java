package com.ghyinc.finance.global.exception;

public class InquiryClaimExpiredException extends InquiryRequestException {
    public InquiryClaimExpiredException() {
        super("요청 처리 시간이 초과되었습니다. 다시 시도해주세요.");
    }
}

package com.ghyinc.finance.global.exception;

import lombok.Getter;

/**
 * 존재하지 않는 조회 식별번호(inquiryNo). 메시지는 기존 응답과 동일하게 유지한다.
 */
@Getter
public class InquiryNotFoundException extends InquiryRequestException {
    private final String inquiryNo;

    public InquiryNotFoundException(String inquiryNo) {
        this("존재하지 않는 조회이력입니다: " + inquiryNo, inquiryNo);
    }

    public InquiryNotFoundException(String message, String inquiryNo) {
        super(message);
        this.inquiryNo = inquiryNo;
    }

    /**
     * 내부 흐름에서 DB id로 찾지 못한 경우
     */
    public static InquiryNotFoundException ofId(long id) {
        return new InquiryNotFoundException("존재하지 않는 조회 이력: " + id, null);
    }
}

package com.ghyinc.finance.global.exception;

/**
 * 당일 이미 한도조회를 진행한 경우
 */
public class DuplicateInquiryException extends InquiryRequestException {
    public DuplicateInquiryException() {
        super("오늘은 이미 한도조회를 진행했습니다.");
    }
}

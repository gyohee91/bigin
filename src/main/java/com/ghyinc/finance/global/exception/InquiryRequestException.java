package com.ghyinc.finance.global.exception;

/**
 * 한도조회 요청을 거절하는 비즈니스 예외의 부모. 핸들러는 이 타입 하나로 400을 응답한다.
 * 사유별 하위 클래스가 없는 일반 거절(입력값 검증 등)은 이 클래스를 직접 쓴다.
 */
public class InquiryRequestException extends RuntimeException {
    public InquiryRequestException(String message) {
        super(message);
    }
}

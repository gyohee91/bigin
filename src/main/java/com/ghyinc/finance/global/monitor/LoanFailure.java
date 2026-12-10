package com.ghyinc.finance.global.monitor;

import com.ghyinc.finance.domain.loan.enums.BusinessFailureType;

/**
 * errormonitor가 급증을 감지하는 비즈니스 실패 이벤트의 종류. 추가할 때는 여기에만 값을 늘린다
 */
public enum LoanFailure implements BusinessFailureType {
    /** 제휴사 한도조회 전송 실패 (타임아웃, 5xx, CB OPEN 등 포함) */
    LIMIT_INQUIRY_FAILED,
    /** 제휴사 한도결과 콜백 검증 실패 (존재하지 않는 조회번호, 포맷 오류) */
    CALLBACK_INVALID
}

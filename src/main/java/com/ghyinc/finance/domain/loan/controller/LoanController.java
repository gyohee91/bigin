package com.ghyinc.finance.domain.loan.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.ghyinc.finance.domain.loan.dto.*;
import com.ghyinc.finance.domain.loan.service.*;
import com.ghyinc.finance.global.common.ApiCommResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@Tag(name = "대출 서비스 API", description = "한도조회 및 대출신청 조회")
@Slf4j
@RestController
@RequestMapping("/api/loan")
@RequiredArgsConstructor
public class LoanController {
    private final LoanLimitService loanLimitService;    //한도조회
    private final LoanLimitPollingService loanLimitPollingService;  //FE 폴링
    private final LoanLimitResultService loanLimitResultService;    //한도결과
    private final LoanApplyService loanApplyService;    //대출신청
    private final LoanLimitSummaryService loanLimitSummaryService;  // 한도결과 (요약)

    /** 폴링 응답 페이지 크기 상한. FE 기본값은 20 */
    private final int MAX_POLL_PAGE_SIZE = 100;
    /** 업무 식별번호 형식. Redis 키(poll:{inquiryNo}:...)에 들어가므로 { } : 공백 등은 허용하지 않는다. */
    static final String INQUIRY_NO_PATTERN = "^[A-Za-z0-9_-]{1,64}$";

    @Operation(
            summary = "금리 한도조회",
            description = "제휴 금융사를 대상으로 금리 한도조회 API 전송"
    )
    @ApiResponses({
            @ApiResponse(
                    responseCode = "200",
                    description = "한도조회 요청 성공",
                    content = @Content(schema = @Schema(implementation = LoanLimitInquiryResponse.class))
            ),
            @ApiResponse(responseCode = "400", description = "잘못된 요청"),
            @ApiResponse(responseCode = "500", description = "서버 오류")
    })
    @PostMapping("/request-compare-loan")
    public ResponseEntity<ApiCommResponse<LoanLimitInquiryResponse>> requestCompareLoan(
            @Valid @RequestBody LoanLimitRequest request
    ) {
        LoanLimitInquiryResponse response = loanLimitService.requestCompareLoan(request);

        return ResponseEntity.ok(ApiCommResponse.success("한도조회 요청 성공", response));
    }


    @Operation(summary = "한도결과 수신 API", description = "금융사로부터 한도조회 결과를 수신")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "처리 성공"),
            @ApiResponse(responseCode = "400", description = "잘못된 요청"),
            @ApiResponse(responseCode = "500", description = "서버 오류")
    })
    @PostMapping("/response-compare-loan-result")
    public ResponseEntity<ResultResponse> responseCompareLoanResult(
            @Parameter(
                    description = "금융사 코드",
                    example = "LINE_BANK",
                    required = true,
                    in = ParameterIn.HEADER
            )
            @RequestHeader("X-Partner-Code") String requestPartnerCode,
            @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    description = "한도결과 요청",
                    content = @Content(
                            mediaType = MediaType.APPLICATION_JSON_VALUE,
                            examples = @ExampleObject(value = "{" +
                                    "   \"preScrResultList\": [" +
                                    "       {" +
                                    "           \"loReqtNo\": \"LR20260311A3F2C891\"," +
                                    "           \"productCode\": \"KA_PERSONAL_001\"," +
                                    "           \"resultCode\": \"00\"," +
                                    "           \"amount\": 30000000," +
                                    "           \"interestRate\": 4.5," +
                                    "           \"resultCode\": \"00\"" +
                                    "       }" +
                                    "   ]" +
                                    "}")
                    )
            )
            @RequestBody JsonNode reqBody
    ) {
       ResultResponse response = loanLimitResultService.responseCompareLoanResult(requestPartnerCode, reqBody);

        return ResponseEntity.ok(response);
    }

    @Operation(summary = "한도조회 결과 조화 (FE 폴링)", description = "한도조회 진행 중 FE에서 일정 간격으로 해당 API 호출하여 한도결과 내역 조회")
    @ApiResponses({
            @ApiResponse(
                    responseCode = "200",
                    description = "처리 성공",
                    content = @Content(schema = @Schema(implementation = LoanApplyResponse.class))
            ),
            @ApiResponse(responseCode = "400", description = "잘못된 요청"),
            @ApiResponse(responseCode = "500", description = "서버 오류")
    })
    @GetMapping("/inquiry/{inquiryNo}")
    public ResponseEntity<ApiCommResponse<LoanLimitPollingResponse>> getInquiryResult(
            @Parameter(description = "업무 식별번호", example = "LL20260416q2g09nhgap", required = true)
            @PathVariable
            @Pattern(regexp = INQUIRY_NO_PATTERN, message = "형식이 올바르지 않습니다")
            String inquiryNo,

            @Parameter(description = "페이지 번호 (0부터 시작)", example = "0")
            @RequestParam(defaultValue = "0")
            @Min(value = 0, message = "0 이상이어야 합니다.")
            int page,

            @Parameter(description = "페이지 크기", example = "20")
            @RequestParam(defaultValue = "20")
            @Min(value = 1, message = "1 이상이어야 합니다")
            @Max(value = MAX_POLL_PAGE_SIZE, message = "100 이하여야 합니다")
            int size,

            @Parameter(description = "직전 응답의 version. 같은 page/size로 폴링할 때만 전달 (page 변경 시 생략)")
            @RequestParam(required = false) Long version
    ) {
        LoanLimitPollingResponse response = loanLimitPollingService.getInquiryResult(inquiryNo, page, size, version);

        return ResponseEntity.ok(ApiCommResponse.success("한도조회 요청 성공", response));
    }

    @Operation(summary = "대출신청 API", description = "고객이 선택한 한도결과 건에 대한 대출신청 진행")
    @ApiResponses({
            @ApiResponse(
                    responseCode = "200",
                    description = "처리 성공",
                    content = @Content(schema = @Schema(implementation = LoanApplyResponse.class))
            ),
            @ApiResponse(responseCode = "400", description = "잘못된 요청"),
            @ApiResponse(responseCode = "500", description = "서버 오류")
    })
    @PostMapping("/apply")
    public ResponseEntity<ApiCommResponse<LoanApplyResponse>> apply(
            @Valid @RequestBody LoanApplyRequest request
    ) {
        LoanApplyResponse response = loanApplyService.apply(request);

        return ResponseEntity.ok(ApiCommResponse.success("대출신청 성공", response));
    }

    @Operation(
            summary = "한도결과 조회 (결과 화면)",
            description = "대출가능/불가 금융사 분류, 상품별 그룹핑을 포함한 결과 화면 전용 요약 화면"
    )
    @ApiResponses({
            @ApiResponse(
                    responseCode = "200",
                    description = "처리 성공",
                    content = @Content(schema = @Schema(implementation = LoanLimitSummaryResponse.class))
            ),
            @ApiResponse(
                    responseCode = "400",
                    description = "잘못된 요청"
            )
    })
    @GetMapping("/inquiry/{inquiryNo}/summary")
    public ResponseEntity<ApiCommResponse<LoanLimitSummaryResponse>> getCompareLoanSummary(
            @Parameter(description = "업무 식별번호", example = "LL20260416q2g09nhgap", required = true)
            @PathVariable String inquiryNo
    ) {
        LoanLimitSummaryResponse response = loanLimitSummaryService.getCompareLoanSummary(inquiryNo);
        return ResponseEntity.ok(ApiCommResponse.success("한도결과 조회 성공", response));
    }
}

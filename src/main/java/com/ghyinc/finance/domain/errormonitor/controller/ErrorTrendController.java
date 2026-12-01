package com.ghyinc.finance.domain.errormonitor.controller;

import com.ghyinc.finance.domain.errormonitor.dto.ErrorTrendResponse;
import com.ghyinc.finance.domain.errormonitor.service.ErrorTrendService;
import com.ghyinc.finance.global.common.ApiCommResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;

@Tag(name = "에러 모니터링 API", description = "에러 급증 감지 / 추이 조회")
@RestController
@RequestMapping("/errors")
@RequiredArgsConstructor
public class ErrorTrendController {
    private final ErrorTrendService errorTrendService;

    private static final long DEFAULT_RANGE_MINUTES = 60;

    @Operation(
            summary = "에러 추이 조회",
            description = "errorType 별 버킷 건수. from/to 생략 시 최근 1시간, 구간은 최대 24시간"
    )
    @GetMapping("/trend")
    public ResponseEntity<ApiCommResponse<ErrorTrendResponse>> trend(
            @Parameter(description = "조회 시작 (ISO-8601, 예: 2026-12-01T10:00:00). 생략 시 to - 1시간")
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime from,
            @Parameter(description = "조회 끝 (미포함). 생략 시 현재")
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime to,
            @Parameter(description = "버킷 크기(초). 60의 배수, 60~3600")
            @RequestParam(defaultValue = "60")
            @Min(value = 60, message = "60 이상이어야 합니다") @Max(value = 3600, message = "3600 이하여야 합니다") int bucketSeconds,
            @Parameter(description = "특정 errorType만 조회 (예: HTTP_5XX:NullPointerException)")
            @RequestParam(required = false) @Size(max = 255, message = "255자 이하여야 합니다") String errorType,
            @Parameter(description = "건수 상위 N개 errorType만 응답")
            @RequestParam(defaultValue = "10")
            @Min(value = 1, message = "1 이상이어야 합니다") @Max(value = 50, message = "50 이하여야 합니다") int top
    ) {
        LocalDateTime resolvedTo = (to != null) ? to : LocalDateTime.now();
        LocalDateTime resolvedFrom = (from != null) ? from : resolvedTo.minusMinutes(DEFAULT_RANGE_MINUTES);
        String type = (errorType == null || errorType.isBlank()) ? null : errorType;
        ErrorTrendResponse response = errorTrendService.getTrend(resolvedFrom, resolvedTo, bucketSeconds, type, top);

        return ResponseEntity.ok(ApiCommResponse.success("에러 추이 조회 성공", response));
    }
}

package com.ghyinc.finance.global.exception;

import com.ghyinc.finance.domain.errormonitor.service.ErrorEventRecorder;
import com.ghyinc.finance.global.common.ErrorResponse;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.common.errors.InvalidRequestException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.concurrent.RejectedExecutionException;
import java.util.stream.Collectors;

@Slf4j
@RestControllerAdvice
@RequiredArgsConstructor
public class GlobalExceptionHandler {
    private final ErrorEventRecorder errorEventRecorder;

    /**
     * 5xx 응답을 에러 모니터링에 기록한다.
     * path는 쿼리스트링/토큰에 섞이지 않도록 getRequestURI()만 쓴다.
     * 예외 처리 중에 모니터링이 또 예외를 내면 안 되므로 어떤 경우에도 삼킨다. OOM 같은 Error는 그대로 올린다
     */
    private void recordServerError(Throwable t, HttpStatus status, HttpServletRequest request) {
        try {
            errorEventRecorder.recordServerError(t, status.value(), request.getRequestURI());
        } catch (Exception e) {
            log.warn("[ErrorMonitor] 5xx 기록 실패: {}", e.toString());
        }
    }

    /**
     * 암호화 처리 오류
     */
    @ExceptionHandler(CryptoException.class)
    public ResponseEntity<ErrorResponse> handleCryptoException(CryptoException e, HttpServletRequest request) {
        log.warn("CryptoException: {}", e.getMessage());
        recordServerError(e, HttpStatus.INTERNAL_SERVER_ERROR, request);

        return ResponseEntity
                .status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ErrorResponse.of("암호화 처리 오류", e.getMessage()));
    }

    /**
     * 지원하지 않는 금융사 등 (비즈니스 요청 오류)
     */
    @ExceptionHandler(InvalidRequestException.class)
    public ResponseEntity<ErrorResponse> handleInvalidRequestException(InvalidRequestException e) {
        log.warn("InvalidRequestException: {}", e.getMessage());

        return ResponseEntity
                .status(HttpStatus.BAD_REQUEST)
                .body(ErrorResponse.of(HttpStatus.BAD_REQUEST.getReasonPhrase(), e.getMessage()));
    }

    /**
     *  외부 API 5xx 에러
     */
    @ExceptionHandler(HttpServerErrorException.class)
    public ResponseEntity<ErrorResponse> handleHttpServerErrorException(HttpServerErrorException e, HttpServletRequest request) {
        log.error("HttpServerErrorException: {}", e.getMessage(), e);
        recordServerError(e, HttpStatus.BAD_GATEWAY, request);

        return ResponseEntity
                .status(HttpStatus.BAD_GATEWAY)
                .body(ErrorResponse.of(HttpStatus.BAD_GATEWAY.getReasonPhrase(), e.getMessage()));
    }

    /**
     *  외부 API 연결 실패
     */
    @ExceptionHandler(ResourceAccessException.class)
    public ResponseEntity<ErrorResponse> handleResourceAccessException(ResourceAccessException e, HttpServletRequest request) {
        log.error("ResourceAccessException: {}", e.getMessage(), e);
        recordServerError(e, HttpStatus.SERVICE_UNAVAILABLE, request);

        return ResponseEntity
                .status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(ErrorResponse.of(HttpStatus.SERVICE_UNAVAILABLE.getReasonPhrase(), e.getMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponse> handleValidationException(MethodArgumentNotValidException e) {
        log.error("MethodArgumentNotValidException: {}", e.getMessage(), e);

        String errorMessage = e.getBindingResult().getFieldErrors().stream()
                .map(error -> error.getField() + ": " + error.getDefaultMessage())
                .collect(Collectors.joining(", "));

        return ResponseEntity.badRequest()
                .body(ErrorResponse.of(HttpStatus.BAD_REQUEST.getReasonPhrase(), errorMessage));
    }

    @ExceptionHandler(AuthenticationFailedException.class)
    public ResponseEntity<ErrorResponse> handleAuthenticationFailedException(AuthenticationFailedException e) {
        log.warn("AuthenticationFailedException: {}", e.getMessage());

        return ResponseEntity
                .status(HttpStatus.UNAUTHORIZED)
                .body(ErrorResponse.of(HttpStatus.UNAUTHORIZED.getReasonPhrase(), e.getMessage()));
    }

    @ExceptionHandler(LockUnavailableException.class)
    public ResponseEntity<ErrorResponse> handleLockUnavailableException(LockUnavailableException e, HttpServletRequest request) {
        log.warn("LockUnavailableException: {}", e.getMessage());
        recordServerError(e, HttpStatus.SERVICE_UNAVAILABLE, request);

        return ResponseEntity
                .status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(ErrorResponse.of(HttpStatus.SERVICE_UNAVAILABLE.getReasonPhrase(), e.getMessage()));
    }

    /**
     * loanLimitExecutor 포화 - 서버 과부하로 요청을 측시 수용할 수 없음
     */
    @ExceptionHandler(RejectedExecutionException.class)
    public ResponseEntity<ErrorResponse> handleRejectedExecutionException(RejectedExecutionException e, HttpServletRequest request) {
        log.warn("RejectedExecutionException: {}", e.getMessage());
        recordServerError(e, HttpStatus.SERVICE_UNAVAILABLE, request);

        return ResponseEntity
                .status(HttpStatus.SERVICE_UNAVAILABLE)
                .header("Retry-After", "5") // 5초 후 재시도 권장
                .body(ErrorResponse.of(
                        HttpStatus.SERVICE_UNAVAILABLE.getReasonPhrase(),
                        "일시적으로 요청이 많아 처리할 수 없습니다. 잠시 후 다시 시도해주세요."));
    }

    /**
     * Hikari 커넥션 풀 고갈 - connect-timeout(3s) 내에 커넥션을 못 받아
     * JpaTransactionManager가 EntityManager/트랜잭션을 열지 못한 경우
     */
    @ExceptionHandler(CannotCreateTransactionException.class)
    public ResponseEntity<ErrorResponse> handleCannotCreateTransactionException(CannotCreateTransactionException e, HttpServletRequest request) {
        log.error("CannotCreateTransactionException (DB 커넥션 풀 고갈 추정): {}", e.getMessage(), e);
        recordServerError(e, HttpStatus.SERVICE_UNAVAILABLE, request);

        return ResponseEntity
                .status(HttpStatus.SERVICE_UNAVAILABLE)
                .header("Retry-After", "3")
                .body(ErrorResponse.of(HttpStatus.SERVICE_UNAVAILABLE.getReasonPhrase(), "일시적으로 요청이 많아 처리할 수 없습니다. 잠시 후 다시 시도해주세요."));
    }

    /**
     * @RequestParam/@PathVariable 의 제약(@Min/@Max/@Pattern) 위반
     * 호출량이 많은 API라 스택트레이스 없이 한 줄만 남긴다.
     */
    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<ErrorResponse> handleHandlerMethodValidationException(HandlerMethodValidationException e) {
        String message = e.getParameterValidationResults().stream()
                .flatMap(result -> result.getResolvableErrors().stream()
                        .map(error -> result.getMethodParameter().getParameterName() + ": " + error.getDefaultMessage()))
                .collect(Collectors.joining());

        return ResponseEntity.badRequest()
                .body(ErrorResponse.of(HttpStatus.BAD_REQUEST.getReasonPhrase(), message));
    }

    /**
     * 숫자 파라미터에 문자열이 오는 등 타입 변환 실패. (캐치율이 먼저 잡아 500이 되던 것을 400으로)
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ErrorResponse> handleTypeMismatchException(MethodArgumentTypeMismatchException e) {
        log.warn("요청 파라미터 타입 오류: {}={}", e.getName(), e.getValue());

        return ResponseEntity.badRequest()
                .body(ErrorResponse.of(HttpStatus.BAD_REQUEST.getReasonPhrase(), e.getMessage() + ": 형식이 올바르지 않습니다"));
    }

    /**
     * 한도조회 요청 거절(중복/처리 중/없음/금융사 없음 등). 400 응답
     */
    @ExceptionHandler(InquiryRequestException.class)
    public ResponseEntity<ErrorResponse> handleInquiryRequestException(InquiryRequestException e) {
        log.warn("{}: {}", e.getClass().getSimpleName(), e.getMessage());

        return ResponseEntity.badRequest()
                .body(ErrorResponse.of(HttpStatus.BAD_REQUEST.getReasonPhrase(), e.getMessage()));
    }

    /**
     * 에러 추이 조회의 구간/버킷 범위 오류
     */
    @ExceptionHandler(ErrorTrendRequestException.class)
    public ResponseEntity<ErrorResponse> handleErrorTrendRequestException(ErrorTrendRequestException e) {
        log.warn("ErrorTrendRequestException: {}", e.getMessage());

        return ResponseEntity.badRequest()
                .body(ErrorResponse.of(HttpStatus.BAD_REQUEST.getReasonPhrase(), e.getMessage()));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorResponse> handleHttpMessageNotReadableException(HttpMessageNotReadableException e) {
        log.warn("요청 본문 파싱 실패: {}", e.getMostSpecificCause().getMessage());
        return ResponseEntity.badRequest()
                .body(ErrorResponse.of(HttpStatus.BAD_REQUEST.getReasonPhrase(), "요청 형식이 올바르지 않습니다"));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleException(Exception e, HttpServletRequest request) {
        if(e instanceof AsyncRequestNotUsableException) {
            return ResponseEntity.noContent().build();
        }

        log.error("Exception: {}", e.getMessage(), e);
        recordServerError(e, HttpStatus.INTERNAL_SERVER_ERROR, request);

        return ResponseEntity.internalServerError()
                .body(ErrorResponse.of(HttpStatus.INTERNAL_SERVER_ERROR.getReasonPhrase(), e.getMessage()));
    }
}

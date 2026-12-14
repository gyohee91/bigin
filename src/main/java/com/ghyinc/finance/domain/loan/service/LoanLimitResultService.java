package com.ghyinc.finance.domain.loan.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.ghyinc.finance.domain.audit.service.AuditLogWriter;
import com.ghyinc.finance.domain.loan.adaptor.callback.LoanLimitResultAdaptor;
import com.ghyinc.finance.domain.loan.adaptor.callback.LoanLimitResultAdaptorFactory;
import com.ghyinc.finance.domain.loan.dto.LoanLimitProductResultDto;
import com.ghyinc.finance.domain.loan.dto.LoanLimitResultRequest;
import com.ghyinc.finance.domain.loan.dto.ResultResponse;
import com.ghyinc.finance.domain.loan.enums.PartnerCode;
import com.ghyinc.finance.domain.loan.enums.PartnerInquiryStatus;
import com.ghyinc.finance.domain.loan.readmodel.InquiryReadModelEvent;
import com.ghyinc.finance.domain.loan.repository.LoanLimitProductResultRepository;
import com.ghyinc.finance.global.event.PartnerCallbackAuditEvent;
import com.ghyinc.finance.global.exception.NoAvailablePartnerException;
import com.ghyinc.finance.global.tracing.TraceLinkStore;
import com.ghyinc.finance.global.tracing.TraceSupport;
import io.opentelemetry.api.trace.Span;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.common.errors.InvalidRequestException;
import org.slf4j.MDC;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.*;

import static com.ghyinc.finance.global.common.LoggingConstants.INQUIRY_NO_KEY;

/**
 * 한도결과 콜백 수신 서비스
 *
 * <p>금융사로부터 한도조회 결과 콜백을 수신하여 선저장된 {@code LoanLimitProductResult}를
 * 갱신하고 {@code LoanLimitInquiry}의 콜백 수신 카운트를 증가시킨다.</p>
 *
 * <h3>콜백 처리 구조</h3>
 * <ul>
 *     <li>금융사별 응답 포맷이 상이하므로 {@link LoanLimitResultAdaptor}를 통해
 *          공통 요청 DTO{@code LoanLimitResultRequest}로 변환한다</li>
 *     <li>동일 Inquiry에 대한 콜백 카운트 증가는 {@code @Lock(PESSIMISTIC_WRITE)} 대신
 *          {@link LoanLimitProductResultRepository#incrementSuccessProductCount} DB 레벨
 *          원자적 UPDATE로 처리한다. 다만 이 UPDATE문의 row lock은 그 자체가 속한 트랜잭션이
 *          커밋될 때까지 유지되므로, 이 메서드처럼 다른 로직(엔티티 flush, outbox INSERT)과
 *          같은 트랜잭션에 묶여 있으면 46개 파트너 fan-out이 여전히 그 트랜잭션 전체 시간만큼
 *          순차 대기하며 Hikari 커넥션을 붙든 채 쌓이는 문제가 재현된다. 그래서 이 증가 호출은
 *          {@link LoanLimitCounterService#incrementSuccessCount}를 통해 별도의
 *          {@code REQUIRES_NEW} 트랜잭션으로 분리 실행하여, UPDATE 직후 바로 커밋·락 해제되게
 *          한다</li>
 * </ul>
 *
 * <h3>콜백 처리 예외 전략</h3>
 * <p>금융사는 응답 코드 (성공/실패 여부)를 기대한다. 처리 중 예외가 발생해도
 * 금융사에 오류 응답을 반환하여 금융사 측 재전송 여부를 제어한다.
 * 예외를 상위로 전파하면 금융사가 응답을 받지 못해 재전송이 반복될 수 있다.</p>
 *
 * @see LoanLimitResultAdaptor
 * @see LoanLimitResultAdaptorFactory
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LoanLimitResultService {
    private final LoanLimitResultAdaptorFactory resultAdaptorFactory;
    private final LoanLimitProductResultRepository loanLimitProductResultRepository;
    private final LoanLimitCounterService loanLimitCounterService;
    private final AuditLogWriter auditLogWriter;
    private final TraceSupport traceSupport;
    private final TraceLinkStore traceLinkStore;
    private final ApplicationEventPublisher applicationEventPublisher;

    private final Clock clock;

    /**
     * 금융사 한도조회 콜백을 수신하여 처리한다
     *
     * <p>요청 본문{@code reqBody}은 금융사별 포맷이므로 {@link LoanLimitResultAdaptor}가
     * 공통 DTO로 변환한다. 변환 후 각 상품 결과를 순차 처리하며 Inquiry 상태를 갱신한다.</p>
     *
     * <h3>처리 순서</h3>
     * <ol>
     *     <li>partnerCode 유효성 검증 및 금융사별 Adaptor 조회</li>
     *     <li>금융사별 요청 포맷을 공통 DTO {@link LoanLimitResultRequest}로 변환</li>
     *     <li>loReqtNo + productCode로 선저장된 ProductResult 조회</li>
     *     <li>중복 수신 및 처리 불가 상태 체크</li>
     *     <li>한도금액, 금리 UPDATE + 콜백 카운트 원자적 증가(DB UPDATE, 락 없음)</li>
     * </ol>
     *
     * <h3>처리 불가 상태 분류</h3>
     * <ul>
     *     <li>{@code SUCCESS}: 이미 처리 완료된 콜백 (중복 수신) → 경고 로그 후 skip</li>
     *     <li>{@code SEND_FAILED / TIMEOUT}: 전송 실패 또는 타임아웃 처리된 건 → skip</li>
     *     <li>{@code SEND_SUCCESS}: 정상 처리 대상</li>
     * </ul>
     *
     * @param requestPartnerCode    금융사 코드 (Path Variable)
     * @param reqBody               금융사별 요청 본문 (금융사 포맷 그대로 수신)
     * @return      금융사에 반환할 처리 결과 응답 DTO
     */
    @Transactional
    public ResultResponse responseCompareLoanResult(String requestPartnerCode, JsonNode reqBody) {
        PartnerCode partnerCode = Optional.of(PartnerCode.valueOf(requestPartnerCode))
                .orElseThrow(() -> new NoAvailablePartnerException("유효하지 않은 partnerCode. PartnerCode: " + requestPartnerCode));

        LoanLimitResultAdaptor adaptor = resultAdaptorFactory.getAdaptor(partnerCode);

        // inquiryNo -> 이번 콜백으로 갱신된 상품 결과 (커밋 후 Redis delta 반영용)
        Map<String, List<LoanLimitProductResultDto>> updated = new LinkedHashMap<>();

        try {
            // 금융사별 응답 포맷에 맞는 Adaptor를 선택한다
            LoanLimitResultRequest request = adaptor.convert(reqBody);

            request.getLoanApplyResults()
                    .forEach(item -> {
                        var productResult = loanLimitProductResultRepository.findByLoReqtNoAndProductCode(item.getLoReqtNo(), item.getProductCode())
                                .orElseThrow(() -> new InvalidRequestException("존재하지 않는 식별번호&상품코드. loReqtNo: " + item.getLoReqtNo() + ", productCode: " + item.getProductCode()));

                        String inquiryNo = productResult.getLoanLimitInquiry().getInquiryNo();  // @EntityGraph로 이미 로딩됨

                        // 아이템 처리 구간 동안만 MDC 유지. 한 요청에 여러 inquiryNo가 섞여도 try 종료 시 제거된다
                        try (MDC.MDCCloseable ignored = MDC.putCloseable(INQUIRY_NO_KEY, inquiryNo)) {

                            // SEND_SUCCESS 상태가 아닌 경우 처리 불가 상태로 간주하고 skip한다.
                            // 중복 수신(SUCCESS) 또는 전송 실패/타임아웃된 건은 결과를 덮어쓰지 않는다
                            if(productResult.getStatus() != PartnerInquiryStatus.SEND_SUCCESS) {
                                log.warn("[{}] 처리 불가 상태의 결과 수신. loReqtNo={}, status={}",
                                        partnerCode, item.getLoReqtNo(), productResult.getStatus());

                                if(productResult.getStatus() == PartnerInquiryStatus.SUCCESS) {
                                    log.warn("[{}] 중복 수신. loReqtNo={}",
                                            partnerCode, item.getLoReqtNo());
                                }
                                return;
                            }

                            Span span = traceSupport.startLinked("partner.callback", traceLinkStore.find(inquiryNo, partnerCode));
                            span.setAttribute("partner.code", partnerCode.name());
                            span.setAttribute("inquiry.no", inquiryNo);
                            span.setAttribute("callback.result_code", item.getResultCode().name());

                            traceSupport.inSpan(span, () -> {
                                // 콜백 수신 카운트 증가: 별도 REQUIRES_NEW 트랜잭션으로 분리 실행하여
                                // UPDATE 직후 즉시 커밋·row lock 해제 (프록시 경유 필수 - self-invocation 금지)
                                loanLimitCounterService.incrementSuccessCount(item.getLoReqtNo(), item.getProductCode());
                                productResult.updateResult(item.getResultCode(), item.getAmount(), item.getInterestRate());
                            });

                            // read model 반영 대상 수집 (updateResult 이후 상태 = SUCCESS)
                            var inquiry = productResult.getLoanLimitInquiry();
                            if (inquiry != null && inquiry.getInquiryNo() != null) {
                                updated.computeIfAbsent(inquiry.getInquiryNo(), k -> new ArrayList<>())
                                        .add(InquiryReadModelEvent.toDto(productResult));
                            }

                            // Callback 정상 처리 시
                            auditLogWriter.write(
                                    "PARTNER_CALLBACK",
                                    item.getLoReqtNo(),
                                    PartnerCallbackAuditEvent.builder()
                                            .loReqtNo(item.getLoReqtNo())
                                            .partnerCode(partnerCode)
                                            .productCode(item.getProductCode())
                                            .processed(true)
                                            .resultCode(item.getResultCode())
                                            .occurredAt(LocalDateTime.now(clock))
                                            .build()
                            );
                        }
                    });

            return adaptor.buildResponse(true, "한도결과 API 정상 처리");
        }
        catch (InvalidRequestException e) {
            // 유효성 오류: 금융사에 실패 응답 반환 (재전송 방지)
            log.error("[{}] 한도결과 API 처리 중 오류. message={}", requestPartnerCode, e.getMessage());
            return adaptor.buildResponse(false, e.getMessage());
        }
        catch (Exception e) {
            log.error("[{}] 한도결과 API 처리 중 오류. ", requestPartnerCode, e);
            return adaptor.buildResponse(false, "처리 중 오류가 발생했습니다");
        }
        finally {
            // 예외로 중간에 끊겨도, 이미 dirty-checking으로 커밋될 항목은 Redis에서도 반영되도록 finally에서 발행
            updated.forEach((inquiryNo, items) ->
                    applicationEventPublisher.publishEvent(InquiryReadModelEvent.delta(inquiryNo, null, items)));
        }
    }

    /*
    private void updateWithDistributedLock(PartnerCode partnerCode, LoanLimitResultRequest.LoanApplyResult item, LoanLimitProductResult productResult) {
        String lockKey = "loan:inquiry:lock:" + item.getLoReqtNo();
        lockExecutor.execute(lockKey, 3, 5,
                () -> {
                    var loanLimitInquiry = loanLimitProductResultRepository.findInquiryByLoReqtNoAndProductCode(item.getLoReqtNo(), item.getProductCode())
                            .orElseThrow(() -> new InvalidRequestException("존재하지 않는 한도조회 이력"));

                    loanLimitInquiry.incrementSuccessCount();
                    productResult.updateResult(item.getResultCode(), item.getAmount(), item.getInterestRate());
                },
                () -> log.warn("[{}] 분산 락 획득 실패. loReqtNo={}", partnerCode, item.getLoReqtNo())
        );

        // Callback 정상 처리 시
        auditLogWriter.write(
                                "PARTNER_CALLBACK",
                                item.getLoReqtNo(),
                                PartnerCallbackAuditEvent.builder()
                        .loReqtNo(item.getLoReqtNo())
                        .partnerCode(partnerCode)
                        .productCode(item.getProductCode())
                        .processed(true)
                        .resultCode(item.getResultCode())
                        .occurredAt(LocalDateTime.now())
                        .build()
        );

        // 비관적 Lock으로 동시 수신 시 순차 처리 보장
        //var loanLimitInquiry = loanLimitProductResultRepository.findInquiryByLoReqtNoAndProduceCodeWithLock(item.getLoReqtNo(), item.getProductCode())
        //        .orElseThrow(() -> new InvalidRequestException("존재하지 않는 한도조회 이력"));


        // 콜백 수신 카운트 증가 및 한도결과 UPDATE
        // incrementSuccessCount(): Inquiry의 successProductCount 증가
        //loanLimitInquiry.incrementSuccessCount();
        //productResult.updateResult(item.getResultCode(), item.getAmount(), item.getInterestRate());
    }
    */

}

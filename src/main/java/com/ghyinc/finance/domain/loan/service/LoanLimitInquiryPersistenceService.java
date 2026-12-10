package com.ghyinc.finance.domain.loan.service;

import com.ghyinc.finance.domain.audit.service.AuditLogWriter;
import com.ghyinc.finance.domain.loan.adaptor.dto.LoanLimitAdaptorRequest;
import com.ghyinc.finance.domain.loan.adaptor.dto.LoanLimitAdaptorResponse;
import com.ghyinc.finance.domain.loan.dto.LoanLimitInquiryResponse;
import com.ghyinc.finance.domain.loan.dto.LoanLimitRequest;
import com.ghyinc.finance.domain.loan.dto.PreparedFanout;
import com.ghyinc.finance.domain.loan.dto.RequestProduct;
import com.ghyinc.finance.domain.loan.entity.LoanLimitInquiry;
import com.ghyinc.finance.domain.loan.entity.LoanLimitProductResult;
import com.ghyinc.finance.domain.loan.entity.LoanLimitResult;
import com.ghyinc.finance.domain.loan.enums.InquiryStatus;
import com.ghyinc.finance.domain.loan.enums.PartnerCode;
import com.ghyinc.finance.domain.loan.enums.PartnerInquiryStatus;
import com.ghyinc.finance.domain.loan.readmodel.InquiryReadModelEvent;
import com.ghyinc.finance.domain.loan.repository.LoanLimitInquiryRepository;
import com.ghyinc.finance.global.common.LoReqtNoGenerator;
import com.ghyinc.finance.domain.loan.config.InquiryPollingProperties;
import com.ghyinc.finance.global.event.LoanLimitCompletedEvent;
import com.ghyinc.finance.global.event.LoanLimitInquiryCreatedEvent;
import com.ghyinc.finance.global.event.PartnerTransmissionAuditEvent;
import com.ghyinc.finance.global.event.PartnerTransmissionBatchAuditEvent;
import com.ghyinc.finance.global.exception.InquiryClaimExpiredException;
import com.ghyinc.finance.global.exception.InquiryNotFoundException;
import com.ghyinc.finance.global.metrics.PartnerSlaMetrics;
import com.ghyinc.finance.global.outbox.service.OutboxEventWriter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * {@link LoanLimitSenderService}의 DB 접근 전용 협력자.
 *
 * <p>과거엔 {@code inquiry()} 메서드 하나가 선저장 → 파트너 팬아웃 대기(join) → 결과반영까지
 * 전부 단일 {@code @Transactional}로 묶여 있어, Hikari 커넥션 1개를 파트너 응답을 기다리는
 * 동안(최대 partnerOrTimeout, 수 초) 계속 붙잡고 있었다. 부하가 걸려 파트너 응답이 느려지면
 * 커넥션 점유시간이 같이 늘어나고, 그만큼 더 많은 동시 커넥션이 필요해지는 피드백 루프가 생겨
 * Hikari 풀이 고갈되는 근본 원인이었다.</p>
 *
 * <p>이 클래스는 DB 트랜잭션이 필요한 구간(최초 접수 / 선저장 / 결과반영 / 실패 처리)만 짧게 분리해서 제공한다.
 * 최초 접수는 Redis 락 경로의 {@link #createLoanLimitInquiry}와 DB 선점 경로의 {@link #completeInquiry}
 * 두 가지다.
 * 파트너 팬아웃 대기(join)는 {@link LoanLimitSenderService#inquiry}에서 트랜잭션 없이 수행되므로
 * 그 구간 동안은 Hikari 커넥션을 전혀 점유하지 않는다.</p>
 *
 * <p>주의(Spring self-invocation): 이 메서드들은 반드시 {@link LoanLimitSenderService}가
 * 별도 빈으로 주입받아 프록시를 통해 호출해야 {@code @Transactional}이 적용된다. 같은 클래스
 * 안에서 내부 메서드 호출로 합치면 AOP 프록시를 거치지 않아 트랜잭션이 시작되지 않는다.</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LoanLimitInquiryPersistenceService {
    private final LoanLimitInquiryRepository loanLimitInquiryRepository;
    private final ProductService productService;
    private final OutboxEventWriter outboxEventWriter;
    private final AuditLogWriter auditLogWriter;
    private final PartnerSlaMetrics partnerSlaMetrics;
    private final LoReqtNoGenerator generator;
    private final InquiryPollingProperties properties;

    private final ApplicationEventPublisher applicationEventPublisher;
    private final Clock clock;

    /**
     * 1단계: 선저장 트랜잭션 (짧게, commit).
     *
     * <p>Result/ProductResult를 금융사·상품당 1건씩 INSERT하고 Inquiry를 IN_PROGRESS로 전이한 뒤
     * 즉시 커밋한다. 파트너 응답을 기다리지 않으므로 Hikari 커넥션 점유시간은 수 ms 수준이다.</p>
     */
    @Transactional
    public PreparedFanout preSave(
            long id,
            List<PartnerCode> partnerCodes,
            LoanLimitAdaptorRequest adaptorRequest
    ) {
        LoanLimitInquiry loanLimitInquiry = loanLimitInquiryRepository.findById(id)
                .orElseThrow(() -> InquiryNotFoundException.ofId(id));

        loanLimitInquiry.updateInquiryStatus(InquiryStatus.IN_PROGRESS);

        // 각 금융사에 대한 Result 선저장
        partnerCodes.forEach(partnerCode -> {
            LoanLimitResult result = LoanLimitResult.builder()
                    .loanLimitInquiry(loanLimitInquiry)
                    .partnerCode(partnerCode)
                    .build();
            loanLimitInquiry.addResult(result);
        });

        // 금융사별 상품 조회 및 ProductResult 선저장 + 팬아웃용 RequestProduct DTO 구성
        Map<PartnerCode, List<RequestProduct>> requestProductMap = partnerCodes.stream()
                .collect(Collectors.toMap(
                        partnerCode -> partnerCode,
                        partnerCode -> productService.getActiveProducts(partnerCode, adaptorRequest.loanType())
                                .stream()
                                .map(product -> {
                                    LoanLimitProductResult productResult =
                                            LoanLimitProductResult.builder()
                                                    .loanLimitInquiry(loanLimitInquiry)
                                                    .loReqtNo(generator.generate("LR")) //신청번호 채번
                                                    .partnerCode(partnerCode)
                                                    .productCode(product.getProductCode())
                                                    .status(PartnerInquiryStatus.PENDING)
                                                    .build();
                                    loanLimitInquiry.addProductResult(productResult);
                                    return RequestProduct.builder()
                                            .loReqtNo(productResult.getLoReqtNo())
                                            .productCode(productResult.getProductCode())
                                            .build();
                                }).toList()
                ));

        // 상품 전체 수 초기화
        int totalProductCount = requestProductMap.values().stream()
                .mapToInt(List::size)
                .sum();
        loanLimitInquiry.initProductCount(totalProductCount);
        applicationEventPublisher.publishEvent(InquiryReadModelEvent.seed(loanLimitInquiry, properties, clock));

        return new PreparedFanout(loanLimitInquiry.getId(), loanLimitInquiry.getInquiryNo(), requestProductMap);
    }

    /**
     * 2단계: 결과반영 트랜잭션 (짧게, 새 트랜잭션).
     *
     * <p>파트너 팬아웃 완료 후 응답을 집계해 Result/ProductResult 상태를 UPDATE하고, Inquiry
     * 최종 상태를 결정한 뒤 Outbox 이벤트를 같은 트랜잭션에 INSERT한다(outbox 패턴 - 비즈니스
     * 엔티티 변경과 이벤트 저장이 항상 같은 트랜잭션에 있어야 한다).</p>
     */
    @Transactional
    public void applyResults(long id, List<LoanLimitAdaptorResponse> adaptorResponses) {
        LoanLimitInquiry loanLimitInquiry = loanLimitInquiryRepository.findById(id)
                .orElseThrow(() -> InquiryNotFoundException.ofId(id));

        Map<PartnerCode, LoanLimitResult> resultMap = loanLimitInquiry.getResults().stream()
                .collect(Collectors.toMap(LoanLimitResult::getPartnerCode, result -> result));
        Map<PartnerCode, List<LoanLimitProductResult>> productResultMap = loanLimitInquiry.getProductResults().stream()
                .collect(Collectors.groupingBy(LoanLimitProductResult::getPartnerCode));

        // 전송 결과에 따라 Result / ProductResult 상태 UPDATE
        // 성공: SEND_SUCCESS, 실패: SEND_FAILED (콜백 대기 여부 결정)
        adaptorResponses.forEach(adaptorResponse -> {
            LoanLimitResult result = resultMap.get(adaptorResponse.partnerCode());

            if (adaptorResponse.success()) {
                result.success(adaptorResponse.resTimeMs());
                productResultMap.getOrDefault(adaptorResponse.partnerCode(), List.of())
                        .forEach(LoanLimitProductResult::sendSuccess);
            } else {
                result.fail(
                        adaptorResponse.failReason(),
                        adaptorResponse.resTimeMs()
                );

                productResultMap.getOrDefault(adaptorResponse.partnerCode(), List.of())
                        .forEach(LoanLimitProductResult::sendFail);
            }

            // 파트너 SLA 지표 - 앱 안에서 바로 기록 (Kafka 경유 불필요)
            partnerSlaMetrics.recordTransmission(adaptorResponse);
        });

        // 파트너 전송 이력 감사 로그 - 조회 1건당 audit_log 1행(전 파트너 결과 묶음), 같은 트랜잭션에서 직접 INSERT
        auditLogWriter.write(
                "PARTNER_TRANSMISSION",
                loanLimitInquiry.getInquiryNo(),
                PartnerTransmissionBatchAuditEvent.of(
                        loanLimitInquiry.getInquiryNo(),
                        adaptorResponses.stream()
                                .map(r -> PartnerTransmissionAuditEvent.from(loanLimitInquiry.getInquiryNo(), r))
                                .toList())
        );

        // 성공 금융사 수에 따라 Inquiry 최종 상태 결정
        // 전체 성공: SUCCESS, 전체 실패: FAILED, 일부 성공: PARTIAL_SUCCESS
        long successCount = adaptorResponses.stream()
                .filter(LoanLimitAdaptorResponse::success).count();
        InquiryStatus resultStatus = successCount == adaptorResponses.size()
                ? InquiryStatus.SUCCESS
                : (successCount == 0 ? InquiryStatus.FAILED : InquiryStatus.PARTIAL_SUCCESS);

        loanLimitInquiry.updateInquiryStatus(resultStatus);
        applicationEventPublisher.publishEvent(InquiryReadModelEvent.delta(
                loanLimitInquiry.getInquiryNo(), resultStatus.name(),
                InquiryReadModelEvent.toDtos(loanLimitInquiry.getProductResults())
        ));

        // 알림 발송 - notification 도메인을 직접 알지 못함
        if (!Objects.equals(InquiryStatus.FAILED, resultStatus)) {
            // Spring 이벤트 발행 (트랜잭션 커밋 후 Kafka 발행 트리거)
            outboxEventWriter.enqueue(
                    "LoanLimitInquiry",
                    loanLimitInquiry.getInquiryNo(),
                    "LOAN_LIMIT_COMPLETED",
                    LoanLimitCompletedEvent.from(loanLimitInquiry)
            );
        }
    }

    /**
     * 선저장/팬아웃/결과반영 중 예상치 못한 예외가 발생했을 때 best-effort로 FAILED 처리한다.
     * 별도의 짧은 트랜잭션으로 수행하므로, preSave()나 applyResults()의 롤백과 무관하게 동작한다.
     */
    @Transactional
    public void markFailed(long id) {
        loanLimitInquiryRepository.findById(id).ifPresentOrElse(
                loanLimitInquiry -> {
                    loanLimitInquiry.updateInquiryStatus(InquiryStatus.FAILED);
                    applicationEventPublisher.publishEvent(
                            InquiryReadModelEvent.delta(loanLimitInquiry.getInquiryNo(), "FAILED", List.of()));
                    log.error("한도조회 처리 중 오류로 FAILED 처리. id={}", id);
                },
                () -> log.error("FAILED 처리 대상 조회 이력 없음. id={}", id)
        );
    }

    /**
     * 0단계(Redis 락 경로): 한도조회 이력(Inquiry) 최초 INSERT 트랜잭션 (짧게, commit).
     *
     * <p>{@code dedupKey} 를 함께 저장하므로, 락을 우회해 들어온 동시 요청은 이 INSERT 에서
     * unique 위반({@code DataIntegrityViolationException})으로 걸러진다. 변환은 호출자가 한다.
     * Redis 장애 시의 접수는 {@link #completeInquiry}를 사용한다.</p>
     *
     * <p>사용자 요청을 받아 {@link LoanLimitInquiry} 로우 하나만 생성해 즉시 커밋한다.
     * 파트너별 Result/ProductResult 선저장은 여기서 하지 않는다 - 그건 {@link #preSave}가
     * AFTER_COMMIT 이후 별도 트랜잭션에서 처리한다. 이 메서드는 최소한의 INSERT 한 건뿐이므로
     * Hikari 커넥션 점유 시간은 수 ms 수준이다.</p>
     *
     * <p>커밋 후 {@link LoanLimitInquiryCreatedEvent}를 발행해 실제 파트너 팬아웃 트리거를
     * {@link LoanLimitEventHandler#handleInquiryCreated}에 위임한다. 이벤트를 AFTER_COMMIT
     * 시점에만 처리하도록 함으로써, 커밋 전에 파트너 콜백이 먼저 도착해 Inquiry를 아직
     * 조회할 수 없는 Race Condition을 막는다.</p>
     */
    @Transactional
    public LoanLimitInquiryResponse createLoanLimitInquiry(
            LoanLimitRequest request,
            List<PartnerCode> activePartnerCodes,
            LoanLimitAdaptorRequest adaptorRequest,
            String dedupKey
    ) {
        // LoanLimitInquiry INSERT: 조회 식별번호(inquiryNo) 채번 후 저장
        LoanLimitInquiry inquiry = LoanLimitInquiry.builder()
                .inquiryNo(generator.generate("LL"))
                .userId(request.userId())
                .name(request.name())
                .ci(request.ci())
                .jobType(request.jobType())
                .jobName(request.jobName())
                .joinDate(request.joinDate())
                .loanType(request.loanType())
                .carNo(request.carNo())
                .agreePersonalCreditInfo(request.agreePersonalCreditInfo())
                .agreePersonalCreditTime(request.agreePersonalCreditTime())
                .dedupKey(dedupKey)
                .build();

        loanLimitInquiryRepository.save(inquiry);

        // 트랜잭션 커밋 후 비동기 전송을 위해 Spring 이벤트를 발행한다.
        // AFTER_COMMIT 이후 처리를 보장하기 위해 직접 호출 대신 이벤트를 사용한다
        applicationEventPublisher.publishEvent(
                LoanLimitInquiryCreatedEvent.builder()
                        .id(inquiry.getId())
                        .activePartnerCodes(activePartnerCodes)
                        .adaptorRequest(adaptorRequest)
                        .build()
        );

        return LoanLimitInquiryResponse.from(inquiry, properties, clock);
    }

    /**
     * 0단계(DB 선점 경로): 선점해 둔 ACCEPTED 건을 PENDING 으로 완료하고 팬아웃 이벤트를 발행한다.
     *
     * <p>{@link LoanLimitInquiryClaimService#claim}으로 만든 최소 행에 대해,
     * ① {@code transit(ACCEPTED→PENDING)} CAS 로 상태를 확정하고 ② 요청 정보를 채운 뒤
     * ③ {@link LoanLimitInquiryCreatedEvent}를 발행한다. 이후 흐름은 {@link #createLoanLimitInquiry}와 동일하다.</p>
     *
     * @throws InquiryClaimExpiredException CAS 가 0건일 때 - 이미 다른 주체(장애 복구 배치 등)가 FAILED 로 돌린 경우
     */
    @Transactional
    public LoanLimitInquiryResponse completeInquiry(
            String inquiryNo,
            LoanLimitRequest request,
            List<PartnerCode> activePartnerCodes,
            LoanLimitAdaptorRequest adaptorRequest
    ) {
        // 다른 주체(장애 복구 배치 등)가 먼저 FAILED 로 돌렸다면 0건 → 중단 (이미 슬롯이 해제된 건을 되살리지 않음)
        if (loanLimitInquiryRepository.transit(inquiryNo, InquiryStatus.ACCEPTED, InquiryStatus.PENDING, LocalDateTime.now(clock)) == 0) {
            throw new InquiryClaimExpiredException();
        }
        LoanLimitInquiry inquiry = loanLimitInquiryRepository.findByInquiryNo(inquiryNo).orElseThrow();
        inquiry.applyRequest(request);

        // 트랜잭션 커밋 후 비동기 전송을 위해 Spring 이벤트를 발행한다.
        // AFTER_COMMIT 이후 처리를 보장하기 위해 직접 호출 대신 이벤트를 사용한다
        applicationEventPublisher.publishEvent(
                LoanLimitInquiryCreatedEvent.builder()
                        .id(inquiry.getId())
                        .activePartnerCodes(activePartnerCodes)
                        .adaptorRequest(adaptorRequest)
                        .build()
        );
        return LoanLimitInquiryResponse.from(inquiry, properties, clock);
    }
}

package com.ghyinc.finance.domain.loan.service;

import com.ghyinc.finance.domain.audit.service.AuditLogWriter;
import com.ghyinc.finance.domain.loan.adaptor.dto.LoanLimitAdaptorRequest;
import com.ghyinc.finance.domain.loan.adaptor.dto.LoanLimitAdaptorResponse;
import com.ghyinc.finance.domain.loan.adaptor.impl.LoanLimitAdaptor;
import com.ghyinc.finance.domain.loan.dto.PreparedFanout;
import com.ghyinc.finance.domain.loan.dto.ProductCache;
import com.ghyinc.finance.domain.loan.entity.LoanLimitInquiry;
import com.ghyinc.finance.domain.loan.enums.InquiryStatus;
import com.ghyinc.finance.domain.loan.enums.JobType;
import com.ghyinc.finance.domain.loan.enums.LoanType;
import com.ghyinc.finance.domain.loan.enums.PartnerCode;
import com.ghyinc.finance.domain.loan.factory.LoanLimitAdaptorFactory;
import com.ghyinc.finance.domain.loan.fixture.LoanLimitInquiryFixture;
import com.ghyinc.finance.domain.loan.repository.LoanLimitInquiryRepository;
import com.ghyinc.finance.global.common.LoReqtNoGenerator;
import com.ghyinc.finance.domain.loan.config.InquiryPollingProperties;
import com.ghyinc.finance.global.event.LoanLimitCompletedEvent;
import com.ghyinc.finance.global.exception.ExternalApiFailException;
import com.ghyinc.finance.global.metrics.PartnerSlaMetrics;
import com.ghyinc.finance.global.outbox.service.OutboxEventWriter;
import com.ghyinc.finance.global.tracing.TraceLinkStore;
import com.ghyinc.finance.global.tracing.TraceSupport;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.opentelemetry.api.OpenTelemetry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.mock;

@ExtendWith(MockitoExtension.class)
class LoanLimitSenderServiceTest {
    // 트랜잭션 분리 이후 LoanLimitSenderService는 DB 접근이 없고
    // LoanLimitInquiryPersistenceService(선저장/결과반영 트랜잭션 담당)에 위임한다.
    // @InjectMocks 대신 실제 LoanLimitInquiryPersistenceService 인스턴스를 mock 협력자들로
    // 직접 생성해서 주입한다 - 트랜잭션 경계가 바뀌었을 뿐 비즈니스 로직 자체는 동일하므로
    // 엔티티 상태 검증(assertThat(inquiry.getStatus())...)은 그대로 유효하다.
    private LoanLimitSenderService loanLimitSenderService;

    @Mock
    private LoanLimitInquiryRepository loanLimitInquiryRepository;

    @Mock
    private ProductService productService;

    @Mock
    private LoanLimitInquiryPersistenceService persistenceService;

    @Spy
    private TraceSupport traceSupport = new TraceSupport(OpenTelemetry.noop());

    @Mock
    private TraceLinkStore traceLinkStore;

    @Mock
    private LoReqtNoGenerator generator;

    @Mock
    private LoanLimitAdaptorFactory adaptorFactory;

    @Mock
    private OutboxEventWriter outboxEventWriter;

    @Mock
    private AuditLogWriter auditLogWriter;

    @Mock
    private MeterRegistry meterRegistry;

    @Mock
    private ApplicationEventPublisher applicationEventPublisher;

    @Mock
    private PartnerSlaMetrics partnerSlaMetrics;

    private static final Clock CLOCK =
            Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneId.of("Asia/Seoul"));
    private static final InquiryPollingProperties POLLING_PROPERTIES =
            new InquiryPollingProperties(Duration.ofSeconds(60), Duration.ofSeconds(2));

    @BeforeEach
    void setUp() {
        // 실제 영속 서비스 (엔티티 상태 검증용)
        LoanLimitInquiryPersistenceService setUpPersistenceService = new LoanLimitInquiryPersistenceService(
                loanLimitInquiryRepository, productService, outboxEventWriter, auditLogWriter,
                partnerSlaMetrics, generator, POLLING_PROPERTIES, applicationEventPublisher, CLOCK
        );

        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(4);
        executor.setMaxPoolSize(4);
        executor.initialize();

        // orTimeout()이 partnerOrTimeouts.get(partnerCode)를 조회하므로
        // 테스트에서 사용하는 모든 PartnerCode에 대해 값을 채워준다.
        Map<PartnerCode, Duration> partnerOrTimeouts = Map.of(
                PartnerCode.KAKAO_BANK, Duration.ofSeconds(5),
                PartnerCode.TOSS_BANK, Duration.ofSeconds(5),
                PartnerCode.LINE_BANK, Duration.ofSeconds(5),
                PartnerCode.KB_CAPITAL, Duration.ofSeconds(5)
        );

        loanLimitSenderService = new LoanLimitSenderService(
                adaptorFactory, setUpPersistenceService, traceSupport, traceLinkStore,
                executor, partnerOrTimeouts, meterRegistry
        );
    }

    private LoanLimitInquiry buildInquiry() {
        return LoanLimitInquiryFixture.builder()
                .id(1L)
                .userId(1L)
                .name("윤교희")
                .ci("")
                .jobType(JobType.EMPLOYEE)
                .jobName("오케이")
                .loanType(LoanType.PERSONAL_CREDIT)
                .build();
    }

    private ProductCache buildProductCache(String productCode, PartnerCode partnerCode) {
        return ProductCache.builder()
                .id(1L)
                .productCode(productCode)
                .productName("신용상품")
                .loanType(LoanType.PERSONAL_CREDIT)
                .partnerCode(partnerCode)
                .active(true)
                .build();
    }

    @Test
    @DisplayName("전송 성공 - LoanLimitResult SUCCESS, Inquiry SUCCESS")
    void inquiry_sendSuccess() {
        // given
        LoanLimitInquiry inquiry = this.buildInquiry();
        given(loanLimitInquiryRepository.findById(1L)).willReturn(Optional.of(inquiry));

        ProductCache productCache = this.buildProductCache("P060100206", PartnerCode.LINE_BANK);
        given(productService.getActiveProducts(PartnerCode.LINE_BANK, LoanType.PERSONAL_CREDIT))
                .willReturn(List.of(productCache));
        given(generator.generate("LR")).willReturn("LR20260410AAA");

        LoanLimitAdaptor adaptor = mock(LoanLimitAdaptor.class);
        given(adaptorFactory.getAdaptor(PartnerCode.LINE_BANK)).willReturn(adaptor);
        given(adaptor.inquireLimit(eq(PartnerCode.LINE_BANK), any()))
                .willReturn(LoanLimitAdaptorResponse.success(PartnerCode.LINE_BANK, 100L));

        LoanLimitAdaptorRequest adaptorRequest = LoanLimitAdaptorRequest.builder()
                .name("윤교희")
                .rrno("9102131234567")
                .jobType(JobType.EMPLOYEE)
                .jobName("오케이")
                .loanType(LoanType.PERSONAL_CREDIT)
                .build();

        // when
        loanLimitSenderService.inquiry(1L, List.of(PartnerCode.LINE_BANK), adaptorRequest);

        // then
        //then(loanLimitEventPublisher).should().publishCompletedEvent(any());

        // Outbox 저장/이벤트 발행 자체는 OutboxEventWriterTest에서 검증하므로
        // 여기서는 "올바른 인자로 enqueue를 호출했는가"만 검증
        ArgumentCaptor<String> aggregateIdCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<LoanLimitCompletedEvent> payloadCaptor = ArgumentCaptor.forClass(LoanLimitCompletedEvent.class);
        then(outboxEventWriter).should().enqueue(
                eq("LoanLimitInquiry"),
                aggregateIdCaptor.capture(),
                eq("LOAN_LIMIT_COMPLETED"),
                payloadCaptor.capture()
        );
        assertThat(aggregateIdCaptor.getValue()).isEqualTo(inquiry.getInquiryNo());
        assertThat(payloadCaptor.getValue().getStatus()).isEqualTo(InquiryStatus.SUCCESS);

        // Spring 이벤트 발행 검증
        //then(applicationEventPublisher).should().publishEvent(any(OutboxCreatedEvent.class));

        assertThat(inquiry.getStatus()).isEqualTo(InquiryStatus.SUCCESS);
        assertThat(inquiry.getResults()).hasSize(1);
        assertThat(inquiry.getResults().get(0).getStatus())
                .isEqualTo(InquiryStatus.SUCCESS);

    }

    @Test
    @DisplayName("전송 실패 - LoanLimitResult FAILED, Inquiry FAILED")
    void inquiry_sendFailed_inquiryFailed() {
        LoanLimitInquiry inquiry = this.buildInquiry();
        given(loanLimitInquiryRepository.findById(1L)).willReturn(Optional.of(inquiry));
        ProductCache productCache = this.buildProductCache("P060100206", PartnerCode.LINE_BANK);
        given(productService.getActiveProducts(any(), any()))
                .willReturn(List.of(productCache));

        LoanLimitAdaptor adaptor = mock(LoanLimitAdaptor.class);
        given(adaptorFactory.getAdaptor(any())).willReturn(adaptor);
        given(adaptor.inquireLimit(any(), any()))
                .willThrow(new ExternalApiFailException("한도조회_ERROR", PartnerCode.LINE_BANK + " 4xx 오류"));
        LoanLimitAdaptorRequest adaptorRequest = LoanLimitAdaptorRequest.builder()
                .name("윤교희")
                .rrno("9102131234567")
                .jobType(JobType.EMPLOYEE)
                .jobName("오케이")
                .loanType(LoanType.PERSONAL_CREDIT)
                .build();

        // when
        loanLimitSenderService.inquiry(1L, List.of(PartnerCode.LINE_BANK), adaptorRequest);

        // then
        assertThat(inquiry.getStatus()).isEqualTo(InquiryStatus.FAILED);
        assertThat(inquiry.getResults().get(0).getStatus())
                .isEqualTo(InquiryStatus.FAILED);
    }

    @Test
    @DisplayName("일부 금융사 전송 성공 - Inquiry PARTIAL_SUCCESS")
    void inquiry_partialSecondSuccess_inquiryPartialSuccess() {
        // given
        LoanLimitInquiry loanLimitInquiry = this.buildInquiry();
        given(loanLimitInquiryRepository.findById(1L)).willReturn(Optional.of(loanLimitInquiry));
        ProductCache kakaoProductCache = this.buildProductCache("TA", PartnerCode.KAKAO_BANK);
        ProductCache tossProductCache = this.buildProductCache("FNQ005", PartnerCode.TOSS_BANK);

        given(productService.getActiveProducts(eq(PartnerCode.KAKAO_BANK), any()))
                .willReturn(List.of(kakaoProductCache));
        given(productService.getActiveProducts(eq(PartnerCode.TOSS_BANK), any()))
                .willReturn(List.of(tossProductCache));
        given(generator.generate("LR")).willReturn("LR20260410AAA", "LR20260410BBB");

        LoanLimitAdaptor kakaoAdaptor = mock(LoanLimitAdaptor.class);
        LoanLimitAdaptor tossAdaptor = mock(LoanLimitAdaptor.class);
        given(adaptorFactory.getAdaptor(PartnerCode.KAKAO_BANK)).willReturn(kakaoAdaptor);
        given(adaptorFactory.getAdaptor(PartnerCode.TOSS_BANK)).willReturn(tossAdaptor);
        given(kakaoAdaptor.inquireLimit(eq(PartnerCode.KAKAO_BANK), any()))
                .willReturn(LoanLimitAdaptorResponse.success(PartnerCode.KAKAO_BANK, 100L));
        given(tossAdaptor.inquireLimit(eq(PartnerCode.TOSS_BANK), any()))
                .willThrow(new ExternalApiFailException("한도조회_ERROR", "TOSS_BANK 5xx 오류"));

        LoanLimitAdaptorRequest adaptorRequest = LoanLimitAdaptorRequest.builder()
                .name("윤교희")
                .rrno("9102131234567")
                .jobType(JobType.EMPLOYEE)
                .jobName("오케이")
                .loanType(LoanType.PERSONAL_CREDIT)
                .build();

        // when
        loanLimitSenderService.inquiry(1L, List.of(PartnerCode.KAKAO_BANK, PartnerCode.TOSS_BANK), adaptorRequest);

        // then
        assertThat(loanLimitInquiry.getStatus()).isEqualTo(InquiryStatus.PARTIAL_SUCCESS);
        assertThat(loanLimitInquiry.getResults()).hasSize(2);
    }

    @Test
    @DisplayName("상품별 신청번호 채번 후 ProductResult에 선저장 - 총 상품 수만큼 INSERT")
    void inquiry_productResultPreSaved_withLoReqtNo() {
        // given
        LoanLimitInquiry inquiry = this.buildInquiry();
        given(loanLimitInquiryRepository.findById(1L)).willReturn(Optional.of(inquiry));
        ProductCache productCache1 = this.buildProductCache("P060100206", PartnerCode.LINE_BANK);
        ProductCache productCache2 = this.buildProductCache("P060100205", PartnerCode.LINE_BANK);
        given(productService.getActiveProducts(eq(PartnerCode.LINE_BANK), any()))
                .willReturn(List.of(productCache1, productCache2));
        given(generator.generate("LR")).willReturn("LR_AAA", "LR_BBB");

        LoanLimitAdaptor adaptor = mock(LoanLimitAdaptor.class);
        given(adaptorFactory.getAdaptor(any())).willReturn(adaptor);
        given(adaptor.inquireLimit(any(), any()))
                .willReturn(LoanLimitAdaptorResponse.success(PartnerCode.LINE_BANK, 100L));

        LoanLimitAdaptorRequest adaptorRequest = LoanLimitAdaptorRequest.builder()
                .name("윤교희")
                .rrno("9102131234567")
                .jobType(JobType.EMPLOYEE)
                .jobName("오케이")
                .loanType(LoanType.PERSONAL_CREDIT)
                .build();

        // when
        loanLimitSenderService.inquiry(1L, List.of(PartnerCode.LINE_BANK), adaptorRequest);

        // then
        assertThat(inquiry.getProductResults()).hasSize(2);
        assertThat(inquiry.getProductResults().get(0).getLoReqtNo()).isEqualTo("LR_AAA");
        assertThat(inquiry.getProductResults().get(1).getLoReqtNo()).isEqualTo("LR_BBB");
        assertThat(inquiry.getTotalProductCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("inquiry - partnerApiExecutor 제출 거절 시 거절 카운터가 증가하고 THREAD_POOL_EXHAUSTED 실패로 집계")
    void inquiry_whenExecutorRejects_incrementsCounterAndReportsFailure() {
        PartnerCode code = PartnerCode.LINE_BANK;
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        Executor rejecting = task -> {
            throw new RejectedExecutionException("queue full");
        };
        LoanLimitSenderService sender = new LoanLimitSenderService(
                adaptorFactory, persistenceService, traceSupport, traceLinkStore,
                rejecting, Map.of(code, Duration.ofSeconds(1)), registry
        );
        given(adaptorFactory.getAdaptor(code)).willReturn(mock(LoanLimitAdaptor.class));
        given(persistenceService.preSave(eq(1L), anyList(), any()))
                .willReturn(new PreparedFanout(1L, "LR_AAA", Map.of(code, List.of())));

        sender.inquiry(1L, List.of(code), LoanLimitAdaptorRequest.builder().build());

        assertThat(registry.counter("partner.api.executor.rejected", "partner", code.name()).count())
                .isEqualTo(1.0);
        ArgumentCaptor<List<LoanLimitAdaptorResponse>> captor = ArgumentCaptor.forClass(List.class);
        then(persistenceService).should().applyResults(eq(1L), captor.capture());
        assertThat(captor.getValue()).singleElement().satisfies(r -> {
            assertThat(r.success()).isFalse();
            assertThat(r.failReason()).isEqualTo("THREAD_POOL_EXHAUSTED");
        });
    }
}
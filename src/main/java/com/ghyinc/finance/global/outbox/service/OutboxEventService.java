package com.ghyinc.finance.global.outbox.service;

import com.ghyinc.finance.global.outbox.entity.OutboxEvent;
import com.ghyinc.finance.global.outbox.event.OutboxCreatedEvent;
import com.ghyinc.finance.global.outbox.repository.OutboxEventRepository;
import com.ghyinc.finance.global.tracing.TraceSupport;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Scope;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.errors.InvalidRequestException;
import org.slf4j.MDC;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

import static com.ghyinc.finance.global.common.LoggingConstants.INQUIRY_NO_KEY;
import static com.ghyinc.finance.global.common.LoggingConstants.REQUEST_ID_KEY;

/**
 * 트랜잭션 커밋 후 실행
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OutboxEventService {
    private final OutboxEventRepository outboxEventRepository;
    private final TraceSupport traceSupport;
    private final KafkaTemplate<String, Object> kafkaTemplate;

    /**
     * 트랜잭션 커밋 후 즉시 Kafka 발행
     */
    @Async("outboxPublishExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void publishAfterCommit(OutboxCreatedEvent event) {
        // 이벤트가 발행에 필요한 값을 모두 들고 있으므로 방금 저장한 행을 다시 조회(findById)하지 않는다.
        // 별도 트랜잭션(REQUIRES_NEW)도 열지 않는다 - 발행 완료 UPDATE는 repository 메서드가 자기 트랜잭션으로 수행한다.
        this.publishToKafka(event.id(), event.aggregateType(), event.aggregateId(), event.payload(), event.traceparent());
    }

    public void publishToKafka(Long outboxId, String aggregateType, String aggregateId, String payload, String traceparent) {
        String inquiryNo = this.resolveInquiryNo(aggregateType, aggregateId);

        // 저장해둔 traceparent를 부모로 복원 (없으면 새 root span)
        Span span = traceSupport.startFrom("outbox.publish", traceparent);
        span.setAttribute("outbox.id", outboxId);
        span.setAttribute("outbox.aggregate_type", aggregateType);
        if (inquiryNo != null)  span.setAttribute("inquiry.no", inquiryNo);

        // send()는 비동기라 try-with-resources로 scope만 잠깐 열고, span 종료는 콜백에서 한다.
        // (inSpan을 쓰면 send() 호출 직후 span이 끝나서 실제 발행 시간이 측정되지 않는다)
        // MDC는 try 안에서 걸어야 buildRecord가 inquiryNo 헤더를 실을 수 있다. (null이면 resource 생략)
        try(
                Scope ignored = span.makeCurrent();
                MDC.MDCCloseable ignoredMdc = this.mdcOf(inquiryNo)
        ) {
            // 알 수 없는 aggregateType은 기존처럼 예외를 그대로 전파
            ProducerRecord<String, Object> record = this.buildRecord(
                    this.resolveTopic(aggregateType), aggregateId, payload);
            span.setAttribute("messaging.destination.name", record.topic());
            this.send(record, outboxId, span, inquiryNo);
        } catch (InvalidRequestException e) {
            span.recordException(e);
            span.setStatus(StatusCode.ERROR);
            span.end();
            throw e;
        }
    }

    private void send(ProducerRecord<String, Object> record, Long outboxId, Span span, String inquiryNo) {
        try {
            kafkaTemplate.send(record)
                    .whenComplete((result, ex) -> {
                        // 콜백은 kafka producer I/O 스레드에서 실행되어 MDC가 없으므로 다시 건다
                        try (
                                MDC.MDCCloseable ignoredMdc = this.mdcOf(inquiryNo);
                                Scope ignoredScope = span.makeCurrent()
                        ) {
                            try {
                                if(ex != null) {
                                    log.error("Kafka 발행 실패", ex);
                                    span.recordException(ex);
                                    span.setStatus(StatusCode.ERROR);
                                    // 실패 시 PENDING 유지. 배치가 재시도
                                    return;
                                }

                                // 성공 시 PUBLISHED UPDATE (엔티티 로드/merge 없이 id 기준 UPDATE 1건)
                                try {
                                    outboxEventRepository.markAsPublished(outboxId, LocalDateTime.now());
                                } catch (Exception updateEx) {
                                    // 상태 반영 실패 시 PENDING 으로 남아 배치가 재발행한다(at-least-once)
                                    log.error("Outbox PUBLISHED 반영 실패. outboxId={}", outboxId, updateEx);
                                }
                                RecordMetadata metadata = result.getRecordMetadata();
                                if (metadata != null) {
                                    span.setAttribute("messaging.kafka.partition", metadata.partition());
                                    log.info("Kafka 발행 성공. partition={}",
                                            result.getRecordMetadata().partition());
                                }
                            } finally {
                                span.end();     // 콜백 안에서 어떤 예외가 나도 span은
                            }
                        }
                    });
        } catch (Exception e) {
            // send() 자체 실패 (브로커 연결 불가 등)
            log.error("Kafka send() 실패. outboxId={}", outboxId, e);
            span.recordException(e);
            span.setStatus(StatusCode.ERROR);
            span.end();
            // PENDING 유지 -> 배치 재시도
        }
    }

    /**
     * 배치 재시도 전용 - 결과를 동기적으로 기다려야 PUBLISHED/FAILED를 정확히 반영할 수 있다.
     * 즉시발행 경로(publishAfterCommit)에서는 절대 호출 금지 - loanLimitExecutor 스레드를
     * Kafka ack 대기로 묶고 Hikari 커넥션도 그동안 물게 된다.
     */
    public boolean publishToKafkaSync(OutboxEvent outboxEvent, Duration timeout) {
        String inquiryNo = this.resolveInquiryNo(outboxEvent.getAggregateType(), outboxEvent.getAggregateId());

        // 원래 요청 trace를 부모로 복원: "5분 뒤 재시도로 발행됨"이 같은 trace에 보인다
        Span span = traceSupport.startFrom("outbox.retry-publish", outboxEvent.getTraceparent());
        span.setAttribute("outbox.id", outboxEvent.getId());
        span.setAttribute("outbox.fail_count", outboxEvent.getFailCount());
        span.setAttribute("outbox.aggregate_type", outboxEvent.getAggregateType());
        if (inquiryNo != null)  span.setAttribute("inquiry.no", inquiryNo);

        return traceSupport.inSpan(span, () -> {
            try (MDC.MDCCloseable ignoredMdc = this.mdcOf(inquiryNo)) {
                try {
                    ProducerRecord<String, Object> record = this.buildRecord(
                            this.resolveTopic(outboxEvent.getAggregateType()),
                            outboxEvent.getAggregateId(),
                            outboxEvent.getPayload());

                    kafkaTemplate.send(record)
                            .get(timeout.toMillis(), TimeUnit.MILLISECONDS);

                    log.info("[{}] Outbox 배치 재시도 발행 성공", outboxEvent.getId());
                    return true;
                } catch (Exception e) {
                    span.recordException(e);
                    span.setStatus(StatusCode.ERROR);
                    log.error("[{}] Outbox 배치 재시도 발행 실패", outboxEvent.getId(), e);
                    return false;
                }
            }
        });
    }

    /**
     * 배치 재시도 결과를 새 트랜잭션에서 반영한다. 다른 스레드(outboxRetryExecutor)에서
     * 넘어온 detached 엔티티를 그대로 쓰지 않고 id로 다시 조회한다.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void applyRetryResult(Long outboxId, boolean success) {
        outboxEventRepository.findById(outboxId).ifPresent(outboxEvent -> {
            if (success) {
                outboxEvent.markAsPublished();
            } else {
                outboxEvent.markAsFailed();
            }
        });
    }

    /**
     * ProducerRecord 생성 + 현재 스레드 MDC의 requestId를 Kafka 헤더로 전파한다.
     * Consumer의 RecordInterceptor가 이 헤더로 MDC를 복원한다.
     * (원 요청 스레드 컨텍스트가 없는 배치 재시도 등은 헤더 없음 -> Interceptor가 새 UUID를 발급)
     */
    private ProducerRecord<String, Object> buildRecord(String topic, String key, String payload) {
        ProducerRecord<String, Object> record = new ProducerRecord<>(topic, null, key, payload);

        String requestId = MDC.get(REQUEST_ID_KEY);
        if (requestId != null) {
            record.headers().add(REQUEST_ID_KEY, requestId.getBytes(StandardCharsets.UTF_8));
        }
        String inquiryNo = MDC.get(INQUIRY_NO_KEY);
        if (inquiryNo != null) {
            record.headers().add(INQUIRY_NO_KEY, inquiryNo.getBytes(StandardCharsets.UTF_8));
        }

        // customer가 이어받을 수 있도록 현재의 span의 traceparent를 헤더에 싣는다
        String currentTraceparent = traceSupport.currentTraceparent();
        if (currentTraceparent != null) {
            record.headers().add("traceparent", currentTraceparent.getBytes(StandardCharsets.UTF_8));
        }
        return record;
    }

    /**
     * aggregateType으로 Topic 분기 처리
     */
    private String resolveTopic(String aggregateType) {
        return switch (aggregateType) {
            case "LoanLimitInquiry" -> "loan-limit-completed";
            case "Notification"     -> "notification.send";
            case "PartnerTransmission"  -> "audit.partner-transmission";
            case "PartnerCallback"  -> "audit.partner-callback";
            default -> throw new InvalidRequestException(
                    "알 수 없는 aggregateType: " + aggregateType);
        };
    }

    private String resolveInquiryNo(String aggregateType, String aggregageId) {
        if (Objects.equals("LoanLimitInquiry", aggregateType))  return aggregageId;
        return MDC.get(INQUIRY_NO_KEY);
    }

    /**
     * LoanLimitInquiry는 aggregateId가 곧 inquiryNo. 그 외에는 호출 스레드 MDC(즉시발행 경로)에서 가져온다.
     */
    private MDC.MDCCloseable mdcOf(String inquiryNo) {
        return inquiryNo == null ? null : MDC.putCloseable(INQUIRY_NO_KEY, inquiryNo);
    }
}

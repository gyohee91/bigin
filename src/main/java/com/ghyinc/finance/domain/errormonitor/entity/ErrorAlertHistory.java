package com.ghyinc.finance.domain.errormonitor.entity;

import com.ghyinc.finance.domain.errormonitor.enums.AlertStatus;
import com.ghyinc.finance.domain.errormonitor.enums.DetectedBy;
import com.ghyinc.finance.global.common.BaseTimeEntity;
import jakarta.persistence.*;
import lombok.*;

/**
 * 발송 성공/최종 실패만 기록한다. cooldown으로 억제된 건은 급증 매 건 INSERT가 되므로 메트릭으로만 남긴다.
 */
@Entity
@Table(indexes = @Index(name = "idx_error_alert_history_created", columnList = "created_at"))
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor
public class ErrorAlertHistory extends BaseTimeEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private String errorType;

    private long windowCount;

    private long threshold;

    @Enumerated(EnumType.STRING)
    private DetectedBy detectedBy;

    @Enumerated(EnumType.STRING)
    private AlertStatus status;

    private Long detectionLatencyMs;

    @Column(length = 500)
    private String failReason;
}

package com.ghyinc.finance.domain.errormonitor.entity;

import com.ghyinc.finance.domain.errormonitor.dto.ErrorEventCommand;
import com.ghyinc.finance.domain.errormonitor.enums.ErrorSource;
import com.ghyinc.finance.domain.errormonitor.support.ErrorMonitorTime;
import com.ghyinc.finance.global.common.BaseTimeEntity;
import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

/**
 * 에러 이벤트 이력
 *
 * <p>인덱스 (error_type, occurred_at): DB Fallback의 "errorType 별 윈도우 건수" COUNT와
 * 추이 조회(GET /errors/trend)의 시간 범위 집계용. 등치 컬럼(error_type)을 앞에, 범위 컬럼(occurred_at)을 뒤에 둔다.</p>
 */
@Entity
@Table(
        indexes = {
                @Index(name = "idx_error_event_type_occurred", columnList = "error_type, occurred_at"),
                @Index(name = "idx_error_event_occurred", columnList = "occurred_at")
        }
)
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor
public class ErrorEvent extends BaseTimeEntity {
    private static final int ERROR_TYPE_LENGTH = 255;
    private static final int PATH_LENGTH = 255;
    /** 설정(error-monitor.message-max-length)을 올려도 이 값을 넘겨 INSERT가 깨지지 않도록 하는 컬럼 상한 */
    public static final int MESSAGE_LENGTH = 1000;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(length = ERROR_TYPE_LENGTH)
    private String errorType;

    @Enumerated(EnumType.STRING)
    private ErrorSource source;

    private Integer httpStatus;

    @Column(length = PATH_LENGTH)
    private String path;

    @Column(length = MESSAGE_LENGTH)
    private String message;

    private String requestId;

    private LocalDateTime occurredAt;

    public static ErrorEvent from(ErrorEventCommand command, int messageMaxLength) {
        return ErrorEvent.builder()
                .errorType(truncate(command.errorType().value(), ERROR_TYPE_LENGTH))
                .source(command.source())
                .httpStatus(command.httpStatus())
                .path(truncate(command.path(), PATH_LENGTH))
                .message(truncate(command.message(), Math.min(messageMaxLength, MESSAGE_LENGTH)))
                .requestId(command.requestId())
                .occurredAt(ErrorMonitorTime.toLocal(command.occurredAt()))
                .build();
    }

    /**
     * max 글자 초과 시 자른다. 서로게이트 쌍(이모지 등)이 중간에서 끊기지 않게 한다.
     */
    static String truncate(String value, int max) {
        if (value == null || max < 0 || value.length() <= max)  return value;
        int end = max;
        if (end > 0 && Character.isHighSurrogate(value.charAt(end - 1)))    end--;
        return value.substring(0, end);
    }
}

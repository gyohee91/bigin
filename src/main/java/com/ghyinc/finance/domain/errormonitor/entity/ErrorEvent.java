package com.ghyinc.finance.domain.errormonitor.entity;

import com.ghyinc.finance.domain.errormonitor.dto.ErrorEventCommand;
import com.ghyinc.finance.domain.errormonitor.enums.ErrorSource;
import com.ghyinc.finance.global.common.BaseTimeEntity;
import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;
import java.time.ZoneId;

@Entity
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor
public class ErrorEvent extends BaseTimeEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private String errorType;

    @Enumerated(EnumType.STRING)
    private ErrorSource source;

    private Integer httpStatus;

    private String path;

    private String message;

    private String requestId;

    private LocalDateTime occurredAt;

    public static ErrorEvent from(ErrorEventCommand command, int messageMaxLength) {
        return ErrorEvent.builder()
                .errorType(command.errorType())
                .source(command.source())
                .httpStatus(command.httpStatus())
                .path(command.path())
                .message(command.message())
                .requestId(command.requestId())
                .occurredAt(LocalDateTime.ofInstant(command.occurredAt(), ZoneId.systemDefault()))
                .build();
    }
}

package com.ghyinc.finance.domain.errormonitor.alert;

import com.ghyinc.finance.domain.errormonitor.detector.DetectionResult;
import com.ghyinc.finance.domain.errormonitor.dto.ErrorEventCommand;
import com.ghyinc.finance.domain.errormonitor.support.ErrorType;

import java.time.Instant;
import java.util.List;

/**
 * 알림 1건. 개별 알림(SingleAlert)과 같은 카테고리를 묶은 요약(GroupAlert) 두 가지 뿐이다.
 */
public sealed interface AlertMessage permits SingleAlert, GroupAlert {
    DetectionResult detection();

    int windowSeconds();

    /** 임계값을 넘긴 이벤트의 발생 시각 -> 감지 지연 측정 기준 */
    Instant occurredAt();

    String requestId();

    String sampleMessage();

    /** 이력 저장의 단위. 개별 알림이면 자기 자신 하나 */
    List<SingleAlert> members();

    /** 쿨다운 해제의 단위. 이력에는 안 남는 상한 초과 항목까지 포함한다. */
    List<DetectionResult> releasableDetections();

    default String errorType() {
        return detection().errorType();
    }

    /**
     * errorType의 카테고리 접두사
     */
    default String category() {
        return ErrorType.of(errorType()).category();
    }

    static SingleAlert of(ErrorEventCommand command, DetectionResult detection, int windowSeconds) {
        return SingleAlert.builder()
                .detection(detection)
                .windowSeconds(windowSeconds)
                .occurredAt(command.occurredAt())
                .requestId(command.requestId())
                .sampleMessage(command.message())
                .build();
    }

    /**
     * 같은 카테고리의 개별 알림 여러 건을 하나의 요약 알림으로 만든다.
     */
    static GroupAlert group(List<SingleAlert> members, List<DetectionResult> omittedDetections) {
        return new GroupAlert(members, omittedDetections);
    }

    static SingleAlert.SingleAlertBuilder builder() {
        return SingleAlert.builder();
    }
}


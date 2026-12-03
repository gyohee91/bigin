package com.ghyinc.finance.domain.errormonitor.alert;

import com.ghyinc.finance.domain.errormonitor.detector.DetectionResult;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 같은 카테고리의 알림을 묶은 요약.
 *
 * @param members           알림 목록에 담긴 개별 알림 (1건 이상, 발생 순서)
 * @param omittedDetections 상한(group-max-members) 초과로 목록에서 빠진 항목의 감지 결과.
 *                          이력/본문에는 안 나가지만, 발송 실패 시 쿨다운은 풀어야 하므로 보관한다.
 */
public record GroupAlert(
        List<SingleAlert> members,
        List<DetectionResult> omittedDetections
) implements AlertMessage {

    public GroupAlert {
        if (members == null || members.isEmpty()) {
            throw new IllegalArgumentException("묶음 알림은 멤버가 1건 이상이어야 합니다.");
        }
        members = List.copyOf(members);
        omittedDetections = omittedDetections == null ? List.of() : List.copyOf(omittedDetections);
    }

    /**
     * 요약의 대표 항목 = 첫 멤버. detection/windowSeconds/requestId/sampleMessage는 여기서 가져온다.
     */
    public SingleAlert representative() {
        return members.get(0);
    }

    public int omittedCount() {
        return omittedDetections.size();
    }

    @Override
    public DetectionResult detection() {
        return representative().detection();
    }

    @Override
    public int windowSeconds() {
        return representative().windowSeconds();
    }

    /**
     * 멤버 중 가장 이른 발생 시각 (묶기로 늘어난 감지 지연까지 포함해 측정하기 위해)
     */
    @Override
    public Instant occurredAt() {
        return members.stream().map(SingleAlert::occurredAt)
                .min(Comparator.naturalOrder())
                .orElse(representative().occurredAt());
    }

    @Override
    public String requestId() {
        return representative().requestId();
    }

    @Override
    public String sampleMessage() {
        return representative().sampleMessage();
    }

    @Override
    public List<DetectionResult> releasableDetections() {
        List<DetectionResult> all = new ArrayList<>();
        members.forEach(member -> all.add(member.detection()));
        all.addAll(omittedDetections);
        return all;
    }
}

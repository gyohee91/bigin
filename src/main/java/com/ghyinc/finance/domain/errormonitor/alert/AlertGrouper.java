package com.ghyinc.finance.domain.errormonitor.alert;

import com.ghyinc.finance.domain.errormonitor.config.ErrorMonitorProperties;
import com.ghyinc.finance.domain.errormonitor.detector.DetectionResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

/**
 * 카테고리 단위 묶기(leading + trailing)의 상태 머신. 스레드, 시계, 스케줄러를 모른다.
 *
 * <p>카테고리에서 처음 들어온 알림은 즉시 돌려주고(leading) 윈도우를 연다. 윈도우가 열려 있는 동안의 알림은
 * 버퍼에 쌓고, 윈도우가 끝날 때 {@link #drain}으로 요약 1건(1건뿐이면 개별)을 꺼낸다(trailing)
 * 요약을 꺼냈으면 윈도우를 한 번 더 열어, 폭풍이 이어지는 동안 카테고리당 윈도우마다 최대 1건으로 상한을 건다.</p>
 *
 * <p>타이머를 거는 일은 호출자가 {@code armTimer}로 넘긴다. 윈도우를 열지 말지가 그 결과(true=예약됨,
 * false=예약 못 함)로 정해지므로, 상태 변경과 예약이 한 락 안에서 이루어지도록 이 클래스가 호출한다.
 * 쿨다운은 errorType 단위로 감지 쪽에서 따로 관리하므로 묶기는 "발송"만 합친다.</p>
 *
 * <p>상태는 인스턴스 별이다. 정상 종료 시에는 {@link #drainAll}로 남은 알림을 꺼내 보지만,
 * 프로세스가 비정상 종료되면 버퍼에 남은 알림은 유실된다.</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AlertGrouper {
    private final ErrorMonitorProperties properties;
    private final Map<String, Group> groups = new ConcurrentHashMap<>();

    private static final class Group {
        boolean open;
        final List<SingleAlert> pending = new ArrayList<>();
        // 상한 초과분은 알림 목록에는 넣지 않지만, 발송 실패 시 쿨다운을 풀어야 하므로 감지 결과는 들고 있는다.
        final List<DetectionResult> omitted = new ArrayList<>();
    }

    /**
     * 알림 1건을 넣는다.
     *
     * @param armTimer  윈도우를 새로 열 때 락 안에서 호출된다. 타이머를 걸었으면 true, 걸 수 없으면 false
     *                  (false면 윈도우를 열지 않으므로 묶지 않고 개별 발송으로 둔다)
     * @return  지금 바로 보내야 할 알림. 비어 있으면 윈도우 안이라 버퍼에 쌓였다는 뜻이다.
     */
    public Optional<SingleAlert> offer(SingleAlert message, BooleanSupplier armTimer) {
        Group group = groups.computeIfAbsent(message.category(), k -> new Group());

        synchronized (group) {
            if (group.open) {
                if (group.pending.size() < Math.max(1, properties.getAlert().getGroupMaxMembers())) {
                    group.pending.add(message);
                } else {
                    group.omitted.add(message.detection());
                }
                return Optional.empty();
            }
            // 윈도우가 닫혀 있다 = 이 카테고리의 첫 알림: 즉시 발송하고 윈도우를 연다
            group.open = armTimer.getAsBoolean();
            return Optional.of(message);
        }
    }

    /**
     * 윈도우가 끝났을 때 쌓인 알림을 꺼낸다.
     *
     * <p>쌓인 것이 없으면 윈도우를 닫고 비어 있는 결과를 돌려준다. 있으면 꺼낸 뒤 윈도우를 다시 연다.
     * 재예약({@code armTimer})이 Exception으로 실패하면 윈도우는 닫되 꺼낸 알림은 그대로 돌려준다.
     * Error면 윈도우를 닫고 다시 던진다 (꺼낸 알림은 유실된다).</p>
     */
    public Optional<AlertMessage> drain(String category, BooleanSupplier armTimer) {
        Group group = groups.get(category);
        if (group == null) {
            return Optional.empty();
        }

        synchronized (group) {
            if (group.pending.isEmpty()) {
                group.open = false;     // 윈도우 동안 아무 것도 안 쌓였다 - 다음 FIRED는 다시 즉시 발송
                return Optional.empty();
            }
            AlertMessage toSend = this.takeBatch(group);

            // 요약을 보냈으므로 윈도우를 한번 더 유지한다 (카테고리당 윈도우마다 1건 상한)
            boolean armed = false;
            try {
                armed = armTimer.getAsBoolean();
            } catch (Exception | Error t) {
                log.error("[ErrorMonitor] 알림 묶음 flush 실패. category={}", category, t);
                if (t instanceof Error error)   throw error;
            } finally {
                group.open = armed;
            }
            return Optional.of(toSend);
        }
    }

    /**
     * 버퍼를 비우고 알림 1건으로 만든다. 1건뿐이면 개별, 아니면 요약. 호출자가 group 락을 잡고 있어야 한다.
     */
    private AlertMessage takeBatch(Group group) {
        List<SingleAlert> batch = List.copyOf(group.pending);
        List<DetectionResult> omitted = List.copyOf(group.omitted);
        group.pending.clear();
        group.omitted.clear();
        return (batch.size() == 1 && omitted.isEmpty()) ? batch.get(0) : AlertMessage.group(batch, omitted);
    }

    /**
     * 아직 발송되지 않고 버퍼에 있는 알림 수 (목록에 담긴 것 + 상한 초과 분)
     */
    public long pendingCount() {
        return groups.values().stream()
                .mapToLong(group -> {
                    synchronized (group) {
                        return group.pending.size() + group.omitted.size();
                    }
                }).sum();
    }

    /**
     * 종료 시점에 모든 카테고리의 버퍼를 비운다. 윈도우는 모두 닫고, 타이머는 다시 걸지 않는다.
     * 호출한 쪽이 반환된 알림을 발송해야 한다.
     */
    public List<AlertMessage> drainAll() {
        List<AlertMessage> remaining = new ArrayList<>();
        for (Group group : groups.values()) {
            synchronized (group) {
                group.open = false;
                if (!group.pending.isEmpty()) {
                    remaining.add(this.takeBatch(group));
                }
            }
        }
        return remaining;
    }
}

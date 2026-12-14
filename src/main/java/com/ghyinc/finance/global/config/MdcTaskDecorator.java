package com.ghyinc.finance.global.config;

import io.micrometer.context.ContextSnapshotFactory;
import io.opentelemetry.context.Context;
import org.slf4j.MDC;
import org.springframework.core.task.TaskDecorator;

import java.util.Map;
import java.util.Objects;

/**
 * MDC 복사 후 작업 실행
 */
public class MdcTaskDecorator implements TaskDecorator {
    private static final ContextSnapshotFactory SNAPSHOTS = ContextSnapshotFactory.builder().build();

    @Override
    public Runnable decorate(Runnable runnable) {
        // 호출 스레드의 MDC 스냅샷 복사
        Map<String, String> parentMdcContext = MDC.getCopyOfContextMap();
        // 호출 스레드의 Observation(=현재 span)을 스냅샷으로 캡처 → 작업 스레드에서 복원
        Runnable traced = Context.current().wrap(SNAPSHOTS.captureAll().wrap(runnable));
        return () -> {
            try {
                // 작업 Thread에 MDC 복원
                if(Objects.nonNull(parentMdcContext)) {
                    MDC.setContextMap(parentMdcContext);
                }
                traced.run();
            } finally {
                // 스레드풀 스레드는 재사용되므로 반드시 초기화
                MDC.clear();
            }
        };
    }
}

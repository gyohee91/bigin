package com.ghyinc.finance.global.config;

import io.opentelemetry.context.Context;
import org.slf4j.MDC;
import org.springframework.core.task.TaskDecorator;

import java.util.Map;
import java.util.Objects;

/**
 * MDC 복사 후 작업 실행
 */
public class MdcTaskDecorator implements TaskDecorator {

    @Override
    public Runnable decorate(Runnable runnable) {
        // 호출 스레드의 MDC 스냅샷 복사
        Map<String, String> parentMdcContext = MDC.getCopyOfContextMap();
        // 호출 스레드의 현재 OTel Context(= 현재 span)를 작업 스레드로 복원한다.
        // Micrometer observation 스냅샷(captureAll)은 쓰지 않는다. 복원되는 HTTP observation이
        // 수동으로 만든 span(fanout)을 덮어써서 partner.inquire가 HTTP span 아래로 붙었다.
        Runnable traced = Context.current().wrap(runnable);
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

package com.ghyinc.finance.global.monitor;

import lombok.RequiredArgsConstructor;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.util.ClassUtils;

/**
 * 모든 @Scheduled 메서드를 감싸 실패는 에러 모니터링으로, 성공은 마지막 성공 게이지로 보낸다.
 * 작업별 try/catch를 두지 않아 누락이 생기지 않는다. 예외는 그대로 다시 던진다.
 *
 * <p>한계: 메서드 안에서 예외를 삼키는 작업은 여기서 실패로 보이지 않는다 (그런 곳은 직접 보고 해야한다).
 * 락(@SchedulerLock)을 못 잡아 건너뛴 실행이 성공으로 집계되지 않도록 락 안쪽에서 실행되어야 한다.</p>
 */
@Aspect
@Component
@Order(Ordered.LOWEST_PRECEDENCE)
@RequiredArgsConstructor
public class ScheduledJobMonitorAspect {
    private final ErrorReporter errorReporter;
    private final JobHealthRecorder healthRecorder;

    @Around("@annotation(org.springframework.scheduling.annotation.Scheduled)")
    public Object monitor(ProceedingJoinPoint joinPoint) throws Throwable {
        String jobName = ClassUtils.getUserClass(joinPoint.getTarget()).getSimpleName()
                + "." + joinPoint.getSignature().getName();

        try {
            Object result = joinPoint.proceed();
            healthRecorder.recordSuccess(jobName);
            return result;
        } catch (Throwable t) {
            errorReporter.recordJobFailure(jobName, t);
            throw t;
        }
    }
}

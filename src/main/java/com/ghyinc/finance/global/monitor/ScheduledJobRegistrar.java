package com.ghyinc.finance.global.monitor;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationContext;
import org.springframework.context.event.EventListener;
import org.springframework.core.MethodIntrospector;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.annotation.Schedules;
import org.springframework.stereotype.Component;
import org.springframework.util.ClassUtils;

import java.lang.reflect.Method;
import java.util.Set;
import java.util.TreeSet;

@Slf4j
@Component
@RequiredArgsConstructor
public class ScheduledJobRegistrar {
    private final ApplicationContext context;
    private final JobHealthRecorder healthRecorder;

    @EventListener(ApplicationContext.class)
    public void registerAll() {
        try {
            Set<String> jobNames = this.findJobNames();
            jobNames.forEach(healthRecorder::initialize);
            log.info("[JobMonitor] 스케줄 작업 {}개의 마지막 성공 게이지를 등록했습니다. {}", jobNames.size(), jobNames);
        } catch (RuntimeException e) {
            // 모니터링 준비 실패가 기동을 막으면 안 된다
            log.warn("[JobMonitor] 스케줄 작업 게이지 등록 실패", e);
        }
    }

    private Set<String> findJobNames() {
        Set<String> jobNames = new TreeSet<>();
        for (String beanName : context.getBeanNamesForType(Object.class, true, false)) {
            Class<?> type = context.getType(beanName);
            if (type == null) {
                continue;
            }
            Class<?> userClass = ClassUtils.getUserClass(type);
            Set<Method> methods = MethodIntrospector.selectMethods(userClass,
                    (MethodIntrospector.MetadataLookup<Boolean>)method -> isScheduled(method) ? Boolean.TRUE : null).keySet();
            for (Method method : methods) {
                jobNames.add(ScheduledJobNames.ofType(userClass, method.getName()));
            }
        }
        return jobNames;
    }

    private static boolean isScheduled(Method method) {
        return AnnotatedElementUtils.hasAnnotation(method, Scheduled.class)
                || AnnotatedElementUtils.hasAnnotation(method, Schedules.class);
    }
}

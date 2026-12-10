package com.ghyinc.finance.global.monitor;

import org.springframework.util.ClassUtils;

/**
 * 작업 이름 규칙의 단일 출처. 프록시가 아닌 사용자 클래스의 단순 이름 + "." + 메서드 이름
 */
final class ScheduledJobNames {
    private ScheduledJobNames() {}

    static String of(Object target, String methodName) {
        return ofType(ClassUtils.getUserClass(target), methodName);
    }

    static String ofType(Class<?> userClass, String methodName) {
        return userClass.getSimpleName() + "." + methodName;
    }
}

package com.ghyinc.finance.global.monitor;

import lombok.RequiredArgsConstructor;
import org.springframework.batch.core.job.AbstractJob;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;

/**
 * 컨텍스트의 모든 Job 빈에 공용 리스너를 붙인다. 새 Job을 추가할 때 리스너 연결을 잊어도 보고된다.
 * 리스너는 ObjectProvider로 늦게 가져와 BeanPostProcessor가 일찍 초기화시키는 것을 피한다.
 */
@RequiredArgsConstructor
public class JobFailureReportingPostProcessor implements BeanPostProcessor {
    private final ObjectProvider<JobFailureReportingListener> listener;

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
        if (bean instanceof AbstractJob job) {
            job.registerJobExecutionListener(listener.getObject());
        }
        return bean;
    }
}

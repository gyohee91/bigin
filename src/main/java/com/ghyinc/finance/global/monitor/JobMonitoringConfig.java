package com.ghyinc.finance.global.monitor;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class JobMonitoringConfig {

    /**
     * BeanPostProcessor를 만드는 @Bean 메서드는 static 이어야 설정 클래스가 일찍 초기화되지 않는다
     */
    @Bean
    static JobFailureReportingPostProcessor jobFailureReportingPostProcessor(
            ObjectProvider<JobFailureReportingListener> listener
    ) {
        return new JobFailureReportingPostProcessor(listener);
    }
}

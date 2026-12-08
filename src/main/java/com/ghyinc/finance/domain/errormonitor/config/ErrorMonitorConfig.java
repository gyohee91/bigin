package com.ghyinc.finance.domain.errormonitor.config;

import com.ghyinc.finance.domain.errormonitor.support.ErrorMonitorTime;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.retry.annotation.EnableRetry;

import java.time.Clock;

/**
 * 에러 모니터링 설정. @EnableRetry는 애플리케이션 전역이라 이 클래스에 두지만, 프록시 순서상
 * (@EnableAsync 가 바깥에 씌워진다) 재시도는 alertExecutor 스레드 안에서 수행된다.
 */
@Configuration
@EnableRetry
@EnableConfigurationProperties(ErrorMonitorProperties.class)
public class ErrorMonitorConfig {

    /**
     * errormonitor 전용 시계. 현재 시각과 LocalDateTime 변환이 모두 같은 존(ErrorMonitorTime.ZONE)을 쓴다.
     */
    @Bean
    public Clock errorMonitorClock() {
        return Clock.system(ErrorMonitorTime.ZONE);
    }
}

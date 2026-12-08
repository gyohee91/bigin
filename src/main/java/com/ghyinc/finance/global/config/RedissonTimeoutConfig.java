package com.ghyinc.finance.global.config;

import lombok.extern.slf4j.Slf4j;
import org.redisson.config.BaseConfig;
import org.redisson.spring.starter.RedissonAutoConfigurationCustomizer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Slf4j
@Configuration
public class RedissonTimeoutConfig {

    @Bean
    public RedissonAutoConfigurationCustomizer redissonTimeoutCustomizer(
            @Value("${app.redis.connect-timeout-ms:1000}") int connectTimeoutMs,
            @Value("${app.redis.timeout-ms:300}") int timeoutMs,
            @Value("${app.redis.retry-attempts:1}") int retryAttempts,
            @Value("${app.redis.retry-interval-ms:100}") int retryIntervalMs
    ) {
        return config -> {
            // 자동 설정이 만든 토폴로지(단일/클러스터/센티널)를 그대로 두고 타임아웃만 덮어쓴다.
            // use*()는 이미 설정된 토폴로지면 그 객체를 돌려주고, 다른 토폴로지를 새로 만들지 않는다.
            if (config.isSingleConfig()) {
                apply(config.useSingleServer(), connectTimeoutMs, timeoutMs, retryAttempts, retryIntervalMs);
            } else if (config.isClusterConfig()) {
                apply(config.useClusterServers(), connectTimeoutMs, timeoutMs, retryAttempts, retryIntervalMs);
            } else if (config.isSentinelConfig()) {
                apply(config.useSentinelServers(), connectTimeoutMs, timeoutMs, retryAttempts, retryIntervalMs);
            } else {
                // 마스터/슬레이브, Replicated 등. Redis 장애를 빨리 실패시키는 설정이 빠지므로 눈에 띄게 남긴다.
                log.warn("[Redisson] 타임아웃을 적용하지 못했습니다. 지원하지 않는 토폴로지입니다. (기본값으로 동작)");
            }
        };
    }

    private static void apply(BaseConfig<?> serverConfig, int connectTimeoutMs, int timeoutMs, int retryAttempts, int retryIntervalMs) {
        serverConfig.setConnectTimeout(connectTimeoutMs);
        serverConfig.setTimeout(timeoutMs);
        serverConfig.setRetryAttempts(retryAttempts);
        serverConfig.setRetryInterval(retryIntervalMs);
    }
}

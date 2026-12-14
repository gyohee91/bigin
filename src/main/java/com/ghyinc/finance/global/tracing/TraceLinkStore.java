package com.ghyinc.finance.global.tracing;

import com.ghyinc.finance.domain.loan.enums.PartnerCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.springframework.stereotype.Component;

import java.time.Duration;

@Slf4j
@Component
@RequiredArgsConstructor
public class TraceLinkStore {
    private final RedissonClient redissonClient;

    private static final Duration TTL = Duration.ofHours(1);

    public void save(String inquiryNo, PartnerCode partnerCode, String traceparent) {
        if (traceparent == null)    return;
        try {
            redissonClient.<String>getBucket(key(inquiryNo, partnerCode), StringCodec.INSTANCE)
                    .set(traceparent, TTL);
        } catch (RuntimeException e) {
            log.debug("trace link 저장 실패(무시). inquiryNo={}", inquiryNo, e);   // 관측용이라 best-effort
        }
    }

    public String find(String inquiryNo, PartnerCode partnerCode) {
        try {
            return redissonClient.<String>getBucket(key(inquiryNo, partnerCode), StringCodec.INSTANCE).get();
        } catch (RuntimeException e) {
            log.debug("trace link 조회 실패(무시). inquiryNo={}", inquiryNo, e);
            return null;
        }
    }

    private String key(String inquiryNo, PartnerCode partnerCode) {
        return "trace:link: " + inquiryNo + ":" + partnerCode.name();
    }
}

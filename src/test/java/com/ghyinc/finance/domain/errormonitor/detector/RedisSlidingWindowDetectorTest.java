package com.ghyinc.finance.domain.errormonitor.detector;

import com.ghyinc.finance.domain.errormonitor.config.ErrorMonitorProperties;
import com.ghyinc.finance.domain.errormonitor.enums.DetectedBy;
import com.ghyinc.finance.domain.errormonitor.support.ErrorType;
import org.junit.jupiter.api.*;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.redisson.spring.data.connection.RedissonConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Lua 스크립트 의미 검증. 로컬 Redis 필요.
 */
class RedisSlidingWindowDetectorTest {
    static RedissonClient redissonClient;
    static StringRedisTemplate redis;

    /** 60초 윈도우 경계에 정렬된 고정 시각 (TO / 60_000이 정수) */
    static final long T0 = 1_700_000_040_000L;

    ErrorMonitorProperties properties;
    RedisSlidingWindowDetector detector;
    ErrorType errorType;

    @BeforeAll
    static void connect() {
        try {
            Config config = new Config();
            config.useSingleServer().setAddress("redis://localhost:6379")
                    .setConnectTimeout(500)
                    .setTimeout(300)
                    .setRetryAttempts(0);
            redissonClient = Redisson.create(config);

            StringRedisTemplate redisTemplate = new StringRedisTemplate(new RedissonConnectionFactory(redissonClient));
            redisTemplate.afterPropertiesSet();
            redisTemplate.getConnectionFactory().getConnection().ping();
            redis = redisTemplate;
        } catch (Exception e) {
            if (redissonClient != null) redissonClient.shutdown();
            assumeTrue(false, "로컬 Redis 없음 -> skip");
        }
    }

    @BeforeEach
    void setUp() {
        properties = new ErrorMonitorProperties();
        properties.setWindowSeconds(60);
        properties.setDefaultThreshold(5);
        properties.setCooldownSeconds(300);
        detector = new RedisSlidingWindowDetector(properties, redis);
        errorType = ErrorType.of("HTTP_5XX:T" + UUID.randomUUID().toString().replace("-", ""));
    }

    @AfterEach
    void tearDown() {
        Set<String> keys = redis.keys("ERR{" + errorType + "}:*");
        if (keys != null && !keys.isEmpty())    redis.delete(keys);
    }

    static void disconnect() {
        if (redissonClient != null) redissonClient.shutdown();
    }

    private static Instant at(long offsetMillis) {
        return Instant.ofEpochMilli(T0 + offsetMillis);
    }

    private List<DetectionResult> detectTimes(int times, long offsetMillis) {
        List<DetectionResult> results = new ArrayList<>();
        for (int i = 0; i < times; i++) {
            results.add(detector.detect(errorType, at(offsetMillis)));
        }
        return results;
    }

    @Nested
    @DisplayName("임계값 판정")
    class Threshold {

        @Test
        @DisplayName("임계값 미만이면 NORMAL 이고 추정 건수가 누적된다")
        void belowThreshold_isNormal() {
            List<DetectionResult> results = detectTimes(4, 0);

            assertThat(results).allMatch(r -> r.decision() == DetectionResult.Decision.NORMAL);
            assertThat(results.get(3).estimatedCount()).isEqualTo(4);
            assertThat(results.get(3).cooldownToken()).isNull();
        }

        @Test
        @DisplayName("임계값에 도달한 순간 FIRED, 감지 주체/임계값/토큰이 채워진다")
        void reachingThreshold_fires() {
            detectTimes(4, 0);

            DetectionResult fired = detector.detect(errorType, at(0));

            assertThat(fired.fired()).isTrue();
            assertThat(fired.estimatedCount()).isEqualTo(5);
            assertThat(fired.threshold()).isEqualTo(5);
            assertThat(fired.detectedBy()).isEqualTo(DetectedBy.REDIS);
            assertThat(fired.errorType()).isEqualTo(errorType);
            assertThat(fired.cooldownToken()).isNotBlank();
        }

        @Test
        @DisplayName("카테고리 임계값(CB_OPEN: 1)이 적용되어 첫 건에서 바로 FIRED (thresholdOf 수정 필요)")
        void categoryThreshold_firesOnFirst() {
            properties.getThresholds().put("CB_OPEN", 1L);
            ErrorType cbType = ErrorType.of("CB_OPEN:K" + UUID.randomUUID().toString().replace("-", ""));
            try {
                DetectionResult result = detector.detect(cbType, at(0));

                assertThat(result.fired()).isTrue();
                assertThat(result.threshold()).isEqualTo(1);
            } finally {
                Set<String> keys = redis.keys("ERR:{" + cbType + "}:*");
                if (keys != null && !keys.isEmpty()) redis.delete(keys);
            }
        }

        @Test
        @DisplayName("errorType 정확 일치 임계값이 카테고리 임계값보다 우선한다")
        void exactThreshold_overridesCategory() {
            properties.getThresholds().put("HTTP_5XX", 100L);
            properties.getThresholds().put(errorType.value(), 2L);

            detectTimes(1, 0);
            DetectionResult result = detector.detect(errorType, at(0));

            assertThat(result.fired()).isTrue();
            assertThat(result.threshold()).isEqualTo(2);
        }

        @Test
        @DisplayName("errorType 이 다르면 카운트와 쿨다운이 서로 독립이다")
        void differentErrorTypes_areIndependent() {
            ErrorType other = ErrorType.of("HTTP_5XX:O" + UUID.randomUUID().toString().replace("-", ""));
            try {
                detectTimes(5, 0);   // errorType 은 FIRED 상태

                DetectionResult otherFirst = detector.detect(other, at(0));

                assertThat(otherFirst.decision()).isEqualTo(DetectionResult.Decision.NORMAL);
                assertThat(otherFirst.estimatedCount()).isEqualTo(1);
            } finally {
                Set<String> keys = redis.keys("ERR:{" + other + "}:*");
                if (keys != null && !keys.isEmpty()) redis.delete(keys);
            }
        }
    }

    @Nested
    @DisplayName("슬라이딩 윈도우 가중치")
    class SlidingWindow {

        @BeforeEach
        void highThreshold() {
            properties.setDefaultThreshold(1000);   // 발화 없이 추정치만 본다
        }

        @Test
        @DisplayName("다음 윈도우 초반에는 직전 윈도우 카운트가 남은 비율만큼 반영되고, 시간이 갈수록 줄어든다")
        void previousBucket_decaysWithElapsedRatio() {
            detectTimes(10, 10_000);                               // 버킷 B 에 10건

            // 다음 버킷 경과 25%: floor(10 x 0.75 + 1) = 8
            assertThat(detector.detect(errorType, at(75_000)).estimatedCount()).isEqualTo(8);
            // 다음 버킷 경과 50%: floor(10 x 0.50 + 2) = 7
            assertThat(detector.detect(errorType, at(90_000)).estimatedCount()).isEqualTo(7);
        }

        @Test
        @DisplayName("한 윈도우 이상 지나면 과거 카운트는 영향이 없다")
        void staleBucket_isIgnored() {
            detectTimes(10, 0);

            DetectionResult later = detector.detect(errorType, at(120_000));   // 버킷 B+2

            assertThat(later.estimatedCount()).isEqualTo(1);
        }

        @Test
        @DisplayName("경계 직전/직후에 걸친 급증도 합산되어 감지된다 (고정 윈도우면 놓치는 케이스)")
        void burstAcrossBoundary_isDetected() {
            properties.setDefaultThreshold(5);
            detectTimes(4, 59_000);                                 // 버킷 B 끝자락 4건

            DetectionResult result = detector.detect(errorType, at(60_000));   // 버킷 B+1 첫 건, 경과 0%

            // floor(4 x 1.0 + 1) = 5
            assertThat(result.fired()).isTrue();
        }
    }

    @Nested
    @DisplayName("쿨다운")
    class Cooldown {

        @Test
        @DisplayName("FIRED 이후 임계값 초과 이벤트는 SUPPRESSED, 토큰은 null")
        void afterFired_isSuppressed() {
            detectTimes(5, 0);

            DetectionResult suppressed = detector.detect(errorType, at(0));

            assertThat(suppressed.suppressed()).isTrue();
            assertThat(suppressed.cooldownToken()).isNull();
            assertThat(suppressed.estimatedCount()).isEqualTo(6);
        }

        @Test
        @DisplayName("쿨다운이 끝나면 다시 FIRED 된다")
        void afterCooldownExpires_firesAgain() throws InterruptedException {
            properties.setCooldownSeconds(1);
            detectTimes(5, 0);                                      // FIRED
            assertThat(detector.detect(errorType, at(0)).suppressed()).isTrue();

            Thread.sleep(1_200);

            assertThat(detector.detect(errorType, at(0)).fired()).isTrue();
        }

        @Test
        @DisplayName("본인 토큰으로 해제하면 다음 이벤트가 다시 FIRED 된다")
        void releaseWithOwnToken_allowsNextFire() {
            List<DetectionResult> results = detectTimes(5, 0);
            DetectionResult fired = results.get(4);

            detector.releaseCooldown(errorType, fired.cooldownToken());

            assertThat(detector.detect(errorType, at(0)).fired()).isTrue();
        }

        @Test
        @DisplayName("다른 토큰으로는 해제되지 않는다")
        void releaseWithWrongToken_keepsCooldown() {
            detectTimes(5, 0);

            detector.releaseCooldown(errorType, "someone-else");

            assertThat(detector.detect(errorType, at(0)).suppressed()).isTrue();
        }
    }

    @Nested
    @DisplayName("Redis 키")
    class Keys {

        @Test
        @DisplayName("버킷 키는 2 윈도우, 쿨다운 키는 cooldownSeconds 이내 TTL 을 가진다")
        void ttl_isBounded() {
            detectTimes(5, 0);   // FIRED -> cooldown 키 생성

            Long bucketTtl = redis.getExpire(RedisSlidingWindowDetector.bucketKey(errorType, T0 / 60_000));
            Long cooldownTtl = redis.getExpire(RedisSlidingWindowDetector.cooldownKey(errorType));

            assertThat(bucketTtl).isBetween(1L, 120L);
            assertThat(cooldownTtl).isBetween(1L, 300L);
        }

        @Test
        @DisplayName("세 키 모두 같은 {errorType} 해시태그를 가진다 (Cluster 에서 같은 슬롯)")
        void keys_shareHashTag() {
            String tag = "{" + errorType + "}";

            assertThat(RedisSlidingWindowDetector.bucketKey(errorType, 10)).contains(tag);
            assertThat(RedisSlidingWindowDetector.bucketKey(errorType, 9)).contains(tag);
            assertThat(RedisSlidingWindowDetector.cooldownKey(errorType)).contains(tag);
        }
    }

    @Test
    @DisplayName("동시에 50건이 들어와도 FIRED 는 정확히 1번 (INCR + 쿨다운 획득의 원자성)")
    void concurrent_firesExactlyOnce() throws Exception {
        int threads = 50;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<DetectionResult>> futures = new ArrayList<>();

        try {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    return detector.detect(errorType, at(0));
                }));
            }
            ready.await();
            go.countDown();

            long normal = 0, fired = 0, suppressed = 0;
            for (Future<DetectionResult> future : futures) {
                switch (future.get().decision()) {
                    case NORMAL -> normal++;
                    case FIRED -> fired++;
                    case SUPPRESSED -> suppressed++;
                }
            }

            // threshold 5: 4건 NORMAL, 이후 첫 건 FIRED, 나머지 SUPPRESSED
            assertThat(normal).isEqualTo(4);
            assertThat(fired).isEqualTo(1);
            assertThat(suppressed).isEqualTo(45);
        } finally {
            pool.shutdownNow();
        }
    }
}
package com.lumen.exam.web;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.redisson.api.RAtomicLong;
import org.redisson.api.RedissonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 免登录接口的限流计数器。
 *
 * <p>主计数放 Redis：多实例共享同一份配额，重启不清零，键带 1 分钟窗口后缀、过期 2 分钟自动回收，
 * 不会像"每个 IP 一个常驻限流器"那样把 Redis 键越攒越多。</p>
 *
 * <p>Redis 不可用时降级为进程内令牌桶（与原实现一致），保证限流不会变成"整站 500"：
 * 降级期间配额按实例各自计算，比 Redis 略宽松，但业务上仍是"别把模型额度打爆"的护栏，不会影响正常用户体验。</p>
 */
@Component
public class ExamRateGovernor {

    private static final Logger log = LoggerFactory.getLogger(ExamRateGovernor.class);

    private static final String KEY_PREFIX = "exam:rate:";
    /** Redis 异常后熔断 30 秒，避免每个请求都等一次连接超时 */
    private static final long REDIS_BREAK_MILLIS = 30_000L;
    /** Redis 计数键过期时间：窗口 60 秒 + 60 秒冗余，够跨窗口读，又不会常驻 */
    private static final Duration WINDOW_KEY_TTL = Duration.ofSeconds(120);

    /** 降级用的本地令牌桶：按 IP + 场景，10 分钟无访问自动回收 */
    private final Cache<String, LocalBucket> localBuckets = Caffeine.newBuilder()
        .maximumSize(20_000L)
        .expireAfterAccess(Duration.ofMinutes(10))
        .build();

    /** Redis 客户端：null 表示没有 Redis，直接走本地令牌桶 */
    private final RedissonClient redisson;

    private volatile long redisBrokenUntil = 0L;

    public ExamRateGovernor(RedissonClient redisson) {
        this.redisson = redisson;
    }

    /**
     * 申请一次配额。
     *
     * @param scope      限流场景（chat / api），不同场景各自计数
     * @param client     IP 等客户端标识
     * @param perMinute  每分钟允许次数，&lt;= 0 表示不限流
     * @return 判定结果：是否放行，以及被拒时建议的重试秒数
     */
    public Verdict acquire(String scope, String client, int perMinute) {
        if (perMinute <= 0) {
            return Verdict.ALLOWED;
        }
        String bucketKey = scope + '|' + client;
        if (redisson == null || System.currentTimeMillis() < redisBrokenUntil) {
            return acquireLocal(bucketKey, perMinute);
        }
        try {
            long epochSecond = System.currentTimeMillis() / 1000L;
            long window = epochSecond / 60L;
            RAtomicLong counter = redisson.getAtomicLong(KEY_PREFIX + scope + ':' + client + ':' + window);
            long count = counter.incrementAndGet();
            if (count == 1L) {
                counter.expire(WINDOW_KEY_TTL);
            }
            if (count <= perMinute) {
                return Verdict.ALLOWED;
            }
            return new Verdict(false, Math.max(1L, 60L - epochSecond % 60L));
        } catch (Exception e) {
            redisBrokenUntil = System.currentTimeMillis() + REDIS_BREAK_MILLIS;
            log.warn("[ExamRate] Redis 限流计数不可用，临时降级为本地令牌桶: {}", e.toString());
            return acquireLocal(bucketKey, perMinute);
        }
    }

    private Verdict acquireLocal(String bucketKey, int perMinute) {
        LocalBucket bucket = localBuckets.get(bucketKey, k -> new LocalBucket(perMinute));
        if (bucket.tryAcquire(perMinute)) {
            return Verdict.ALLOWED;
        }
        return new Verdict(false, bucket.secondsUntilNextToken(perMinute));
    }

    /** 限流判定结果 */
    public record Verdict(boolean allowed, long retryAfterSeconds) {
        static final Verdict ALLOWED = new Verdict(true, 0L);
    }

    /**
     * 本地兜底令牌桶：按"每分钟 capacity 次"匀速补充，允许短时突发到 capacity。
     */
    private static final class LocalBucket {
        private final double capacity;
        private double tokens;
        private long lastRefillNanos;

        LocalBucket(int capacity) {
            this.capacity = capacity;
            this.tokens = capacity;
            this.lastRefillNanos = System.nanoTime();
        }

        synchronized boolean tryAcquire(int perMinute) {
            refill(perMinute);
            if (tokens >= 1.0d) {
                tokens -= 1.0d;
                return true;
            }
            return false;
        }

        synchronized long secondsUntilNextToken(int perMinute) {
            refill(perMinute);
            if (tokens >= 1.0d) {
                return 0L;
            }
            double ratePerSecond = perMinute / 60.0d;
            long wait = (long) Math.ceil((1.0d - tokens) / ratePerSecond);
            return Math.max(1L, wait);
        }

        private void refill(int perMinute) {
            long now = System.nanoTime();
            long elapsed = now - lastRefillNanos;
            if (elapsed <= 0) {
                return;
            }
            double refill = elapsed / (double) TimeUnit.SECONDS.toNanos(1) * (perMinute / 60.0d);
            if (refill > 0) {
                tokens = Math.min(capacity, tokens + refill);
                lastRefillNanos = now;
            }
        }
    }
}

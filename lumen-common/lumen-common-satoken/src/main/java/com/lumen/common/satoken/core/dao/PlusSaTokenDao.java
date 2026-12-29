package com.lumen.common.satoken.core.dao;

import cn.dev33.satoken.dao.auto.SaTokenDaoBySessionFollowObject;
import cn.dev33.satoken.util.SaFoxUtil;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.lumen.common.redis.utils.RedisUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Sa-Token持久层接口(使用框架自带RedisUtils实现 协议统一)
 * <p>
 * 采用 caffeine + redis 多级缓存 优化并发查询效率
 * <p>
 * SaTokenDaoBySessionFollowObject 是 SaTokenDao 子集简化了session方法处理
 *
 */
public class PlusSaTokenDao implements SaTokenDaoBySessionFollowObject {

    private static final Logger log = LoggerFactory.getLogger(PlusSaTokenDao.class);

    /**
     * 本地一级缓存。
     *
     * <p>TTL 决定"多节点部署时的失效延迟"：A 节点退出登录只清了 A 的本地缓存和 Redis，
     * B 节点在自己缓存过期前仍会认为该 token 有效。原实现 5s，等于注销后最多 5 秒内
     * 换一台机器还能继续用这个 token 访问。这里收到 1s，把这个窗口压到一次刷新以内，
     * 同时保留"同一请求内多次校验不反复走 Redis"的收益。
     * 需要更严格可设环境变量 SATOKEN_LOCAL_CACHE_SECONDS=0（0 表示禁用本地缓存）。</p>
     */
    private static final long LOCAL_CACHE_SECONDS = Long.getLong("satoken.local-cache-seconds", 1L);

    private static final Cache<String, Object> CAFFEINE = Caffeine.newBuilder()
        // 设置最后一次写入或访问后经过固定时间过期
        .expireAfterWrite(Math.max(0, LOCAL_CACHE_SECONDS), TimeUnit.SECONDS)
        // 初始的缓存空间大小
        .initialCapacity(100)
        // 缓存的最大条数（原 1000 条对在线用户量大的站点会频繁击穿到 Redis）
        .maximumSize(5000)
        .build();

    /** 本地缓存是否启用（0 或负数表示关闭，全部直读 Redis，保证强一致） */
    private static final boolean LOCAL_CACHE_ENABLED = LOCAL_CACHE_SECONDS > 0;

    /**
     * 读取：本地缓存可用则走本地，否则直接走 Redis。
     */
    private Object load(String key) {
        if (!LOCAL_CACHE_ENABLED) {
            return RedisUtils.getCacheObject(key);
        }
        return CAFFEINE.get(key, k -> RedisUtils.getCacheObject(key));
    }

    /**
     * 失效：本地缓存关闭时无需处理。
     */
    private void invalidate(String key) {
        if (LOCAL_CACHE_ENABLED) {
            CAFFEINE.invalidate(key);
        }
    }

    /**
     * 获取Value，如无返空
     */
    @Override
    public String get(String key) {
        Object o = load(key);
        return o instanceof String ? (String) o : (o == null ? null : String.valueOf(o));
    }

    /**
     * 写入Value，并设定存活时间 (单位: 秒)
     */
    @Override
    public void set(String key, String value, long timeout) {
        if (timeout == 0 || timeout <= NOT_VALUE_EXPIRE) {
            return;
        }
        // 判断是否为永不过期
        if (timeout == NEVER_EXPIRE) {
            RedisUtils.setCacheObject(key, value);
        } else {
            RedisUtils.setCacheObject(key, value, Duration.ofSeconds(timeout));
        }
        CAFFEINE.invalidate(key);
    }

    /**
     * 修修改指定key-value键值对 (过期时间不变)
     */
    @Override
    public void update(String key, String value) {
        if (RedisUtils.hasKey(key)) {
            RedisUtils.setCacheObject(key, value, true);
            invalidate(key);
        }
    }

    /**
     * 删除Value
     */
    @Override
    public void delete(String key) {
        if (RedisUtils.deleteObject(key)) {
            invalidate(key);
        }
    }

    /**
     * 获取Value的剩余存活时间 (单位: 秒)
     */
    @Override
    public long getTimeout(String key) {
        long timeout = RedisUtils.getTimeToLive(key);
        // 加1的目的 解决sa-token使用秒 redis是毫秒导致1秒的精度问题 手动补偿
        return timeout < 0 ? timeout : timeout / 1000 + 1;
    }

    /**
     * 修改Value的剩余存活时间 (单位: 秒)
     */
    @Override
    public void updateTimeout(String key, long timeout) {
        RedisUtils.expire(key, Duration.ofSeconds(timeout));
    }


    /**
     * 获取Object，如无返空
     */
    @Override
    public Object getObject(String key) {
        return load(key);
    }

    /**
     * 获取 Object (指定反序列化类型)，如无返空
     *
     * <p>原实现直接用 {@code (T) o} 强转且完全不看 classType：
     * Redis 里存的是 Map（例如 JSON 反序列化没带类型信息）时，
     * 强转会抛 ClassCastException，而调用方拿到的是"缓存已命中"的假象。
     * 现在按真实类型判断，类型不符时按目标类型做一次转换，转换失败当未命中处理。</p>
     *
     * @param key       键名称
     * @param classType 期望类型
     * @return object
     */
    @SuppressWarnings("unchecked")
    @Override
    public <T> T getObject(String key, Class<T> classType) {
        Object o = load(key);
        if (o == null) {
            return null;
        }
        if (classType == null || classType.isInstance(o)) {
            return (T) o;
        }
        try {
            return cn.hutool.core.convert.Convert.convert(classType, o);
        } catch (RuntimeException error) {
            log.warn("登录态缓存类型不匹配，按未命中处理: key={}, expected={}, actual={}",
                key, classType.getName(), o.getClass().getName());
            return null;
        }
    }

    /**
     * 写入Object，并设定存活时间 (单位: 秒)
     */
    @Override
    public void setObject(String key, Object object, long timeout) {
        if (timeout == 0 || timeout <= NOT_VALUE_EXPIRE) {
            return;
        }
        // 判断是否为永不过期
        if (timeout == NEVER_EXPIRE) {
            RedisUtils.setCacheObject(key, object);
        } else {
            RedisUtils.setCacheObject(key, object, Duration.ofSeconds(timeout));
        }
        CAFFEINE.invalidate(key);
    }

    /**
     * 更新Object (过期时间不变)
     */
    @Override
    public void updateObject(String key, Object object) {
        if (RedisUtils.hasKey(key)) {
            RedisUtils.setCacheObject(key, object, true);
            invalidate(key);
        }
    }

    /**
     * 删除Object
     */
    @Override
    public void deleteObject(String key) {
        if (RedisUtils.deleteObject(key)) {
            invalidate(key);
        }
    }

    /**
     * 获取Object的剩余存活时间 (单位: 秒)
     */
    @Override
    public long getObjectTimeout(String key) {
        long timeout = RedisUtils.getTimeToLive(key);
        // 加1的目的 解决sa-token使用秒 redis是毫秒导致1秒的精度问题 手动补偿
        return timeout < 0 ? timeout : timeout / 1000 + 1;
    }

    /**
     * 修改Object的剩余存活时间 (单位: 秒)
     */
    @Override
    public void updateObjectTimeout(String key, long timeout) {
        RedisUtils.expire(key, Duration.ofSeconds(timeout));
    }

    /**
     * 搜索数据
     *
     * <p>缓存 key 必须包含分页与排序参数：原来 key 只有 prefix+keyword，
     * 同一关键词翻到第 2 页时直接命中第 1 页的缓存，用户看到的是"翻页没反应/数据串页"。
     * 分页结果本身也不适合长期缓存，这里只缓存 1s 内的同一页请求（防止同一渲染帧重复查询）。
     */
    @SuppressWarnings("unchecked")
    @Override
    public List<String> searchData(String prefix, String keyword, int start, int size, boolean sortType) {
        String pattern = prefix + "*" + keyword + "*";
        String cacheKey = "search:" + pattern + ":" + start + ":" + size + ":" + sortType;
        if (!LOCAL_CACHE_ENABLED) {
            return doSearch(pattern, start, size, sortType);
        }
        return (List<String>) CAFFEINE.get(cacheKey, k -> doSearch(pattern, start, size, sortType));
    }

    private List<String> doSearch(String pattern, int start, int size, boolean sortType) {
        Collection<String> keys = RedisUtils.keys(pattern);
        List<String> list = new ArrayList<>(keys);
        return SaFoxUtil.searchList(list, start, size, sortType);
    }
}

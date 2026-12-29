package com.lumen.exam.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.UserMessage;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 会话记忆（发给模型的最近若干条上下文）存储。
 *
 * <p>业务定位：这不是"聊天记录"。聊天记录由前端写入平台的 {@code chat_message} 表永久保存；
 * 这里只保存"下一次提问要一起带给模型的前 N 条对话"，属于可丢弃的临时状态，因此：</p>
 * <ol>
 *   <li>主存储放 Redis：后端重启不丢、将来多实例部署可共享；</li>
 *   <li>Redis 不可用时自动降级到进程内 Caffeine，保证问答功能不中断（降级期间重启会丢上下文，但记录仍在数据库）；</li>
 *   <li>过期时间可配（{@code exam.chat.history-idle-minutes}，0 表示不按时间过期），
 *       不设时间过期时由 10000 个会话的容量上限按最久未使用淘汰，避免 Redis/堆无限增长。</li>
 * </ol>
 */
@Component
public class ExamChatMemory {

    private static final Logger log = LoggerFactory.getLogger(ExamChatMemory.class);

    private static final String KEY_PREFIX = "exam:chat:history:";
    /** 会话总数上限：不按时间过期时靠它兜底，防止状态无限增长 */
    private static final long MAX_SESSIONS = 10_000L;
    /** Redis 异常后熔断 30 秒，避免每个请求都等一次超时，把接口拖慢 */
    private static final long REDIS_BREAK_MILLIS = 30_000L;
    /** 单条消息落库前截断，防止异常长文本撑爆 Redis value */
    private static final int MAX_CONTENT_CHARS = 2_000;

    private final ExamChatProperties properties;
    private final ObjectMapper objectMapper;
    /** Redis 客户端：null 表示当前环境没有 Redis（单测或极端降级），直接走进程内缓存 */
    private final RedissonClient redisson;

    /** Redis 不可用时的本地兜底（同样的 key、同样的上限，只是重启会丢） */
    private final Cache<String, List<ChatMessage>> localFallback = Caffeine.newBuilder()
        .maximumSize(MAX_SESSIONS)
        .build();

    private final AtomicLong redisBrokenUntil = new AtomicLong(0L);

    public ExamChatMemory(ExamChatProperties properties, ObjectMapper objectMapper, RedissonClient redisson) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.redisson = redisson;
    }

    /** 读取会话上下文快照（不修改原列表，调用方可安全遍历） */
    public List<ChatMessage> snapshot(String key) {
        if (!redisAvailable()) {
            return snapshotLocal(key);
        }
        try {
            RBucket<String> bucket = redisson.getBucket(KEY_PREFIX + key);
            String json = bucket.get();
            if (json == null || json.isBlank()) {
                return List.of();
            }
            return parse(json);
        } catch (Exception e) {
            markRedisBroken(key, e);
            return snapshotLocal(key);
        }
    }

    /** 追加一轮问答，并把上下文裁剪到配置的上限 */
    public void append(String key, UserMessage user, AiMessage ai) {
        List<ChatMessage> next = new ArrayList<>(snapshot(key));
        next.add(user);
        next.add(ai);
        int max = Math.max(2, properties.getHistoryMaxMessages());
        while (next.size() > max) {
            next.remove(0);
        }
        if (!redisAvailable()) {
            localFallback.put(key, next);
            return;
        }
        try {
            RBucket<String> bucket = redisson.getBucket(KEY_PREFIX + key);
            bucket.set(serialize(next));
            long idleMinutes = properties.getHistoryIdleMinutes();
            if (idleMinutes > 0) {
                bucket.expire(Duration.ofMinutes(idleMinutes));
            }
        } catch (Exception e) {
            markRedisBroken(key, e);
            localFallback.put(key, next);
        }
    }

    /** 清空某个会话的上下文（前端点「新会话」或排查问题时使用） */
    public void clear(String key) {
        localFallback.invalidate(key);
        if (!redisAvailable()) {
            return;
        }
        try {
            redisson.getBucket(KEY_PREFIX + key).delete();
        } catch (Exception e) {
            markRedisBroken(key, e);
        }
    }

    private List<ChatMessage> snapshotLocal(String key) {
        List<ChatMessage> cached = localFallback.getIfPresent(key);
        return cached == null ? List.of() : new ArrayList<>(cached);
    }

    private boolean redisAvailable() {
        return redisson != null && System.currentTimeMillis() >= redisBrokenUntil.get();
    }

    private void markRedisBroken(String key, Exception e) {
        redisBrokenUntil.set(System.currentTimeMillis() + REDIS_BREAK_MILLIS);
        log.warn("[ExamChat] Redis 不可用，会话记忆临时降级为进程内缓存 key={} 原因={}", key, e.toString());
    }

    /** 序列化为 [{"r":"u","c":"..."},{"r":"a","c":"..."}]，避免依赖具体消息类的 Jackson 配置 */
    private String serialize(List<ChatMessage> messages) throws Exception {
        ArrayNode array = objectMapper.createArrayNode();
        for (ChatMessage message : messages) {
            ObjectNode node = array.addObject();
            if (message instanceof UserMessage user) {
                node.put("r", "u");
                node.put("c", truncate(user.singleText()));
            } else if (message instanceof AiMessage ai) {
                node.put("r", "a");
                node.put("c", truncate(ai.text()));
            }
        }
        return objectMapper.writeValueAsString(array);
    }

    private List<ChatMessage> parse(String json) throws Exception {
        JsonNode root = objectMapper.readTree(json);
        if (!root.isArray()) {
            return List.of();
        }
        List<ChatMessage> out = new ArrayList<>(root.size());
        for (JsonNode node : root) {
            String role = node.path("r").asText("");
            String content = node.path("c").asText("");
            if (content.isBlank()) {
                continue;
            }
            if ("u".equals(role)) {
                out.add(UserMessage.from(content));
            } else if ("a".equals(role)) {
                out.add(AiMessage.from(content));
            }
        }
        return out;
    }

    private static String truncate(String text) {
        String value = text == null ? "" : text;
        return value.length() <= MAX_CONTENT_CHARS ? value : value.substring(0, MAX_CONTENT_CHARS);
    }
}

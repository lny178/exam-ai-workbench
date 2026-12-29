package com.lumen.common.redis.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RedissonClient;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * 启动时清掉上一轮进程遗留在 Redis 里的登录会话。
 *
 * <p>换 jar 重启后，旧 token 对应的会话对象可能是按旧字段结构序列化的，
 * 登录时会话并发处理读到这类数据会抛 ServletException，
 * 对外表现就是「登录返回 系统异常，请联系管理员（code 500）」，
 * 而日志里只留一行 ServletException，看不到具体原因，排查成本很高。
 *
 * <p>会话本来就该随进程重启失效，所以这里在启动完成后主动清一次，
 * 从根上避免新旧会话混在一起。清理范围只包含登录 token 与在线用户索引，
 * 不动业务数据（题库、文章、对话记忆等）。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LoginSessionCleaner implements ApplicationRunner {

    /** 与 Sa-Token 的 redis 键前缀、在线用户索引用保持一致 */
    private static final String[] STALE_PATTERNS = {
        "global:Authorization:login:*",
        "000000:online_tokens:*",
    };

    private final RedissonClient redisson;

    @Override
    public void run(ApplicationArguments args) {
        long total = 0;
        for (String pattern : STALE_PATTERNS) {
            try {
                total += redisson.getKeys().deleteByPattern(pattern);
            } catch (Exception e) {
                log.warn("清理旧登录会话 {} 失败，不影响启动：{}", pattern, e.getMessage());
            }
        }
        if (total > 0) {
            log.warn("已清理 {} 个上一进程遗留的登录会话（旧 token 与新代码不兼容会导致登录 500）", total);
        }
    }
}

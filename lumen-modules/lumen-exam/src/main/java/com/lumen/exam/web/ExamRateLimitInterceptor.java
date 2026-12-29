package com.lumen.exam.web;

import java.nio.charset.StandardCharsets;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 高考模块免登录接口的限流入口。
 *
 * <p>业务背景：/exam/** 对外匿名开放（官网/分享页），而它背后是大模型调用与 PDF 光栅化，
 * 属于"单次请求成本高、可被无成本放大"的接口。这里按客户端 IP 做两级配额：</p>
 * <ul>
 *   <li>/exam/chat：{@code exam.rate-limit.chat-per-minute}（默认 6 次/分钟）；</li>
 *   <li>其余 /exam/** 计算型接口：{@code exam.rate-limit.per-minute}（默认 30 次/分钟）。</li>
 * </ul>
 * <p>计数由 {@link ExamRateGovernor} 落在 Redis（多实例共享、重启不清零），Redis 不可用时自动降级为本地计数。
 * 超限返回 429 + JSON，前端可按 code 提示"请求过于频繁"。</p>
 */
@Component
public class ExamRateLimitInterceptor implements HandlerInterceptor {

    private final ExamRateLimitProperties properties;
    private final ExamRateGovernor governor;

    public ExamRateLimitInterceptor(ExamRateLimitProperties properties, ExamRateGovernor governor) {
        this.properties = properties;
        this.governor = governor;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
        throws Exception {
        if (!properties.isEnabled() || "OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        String path = request.getRequestURI();
        boolean chat = path != null && path.contains("/exam/chat");
        int capacity = chat ? properties.getChatPerMinute() : properties.getPerMinute();
        if (capacity <= 0) {
            return true;
        }
        String ip = ExamClientKey.clientIp(request);
        ExamRateGovernor.Verdict verdict = governor.acquire(chat ? "chat" : "api", ip, capacity);
        if (verdict.allowed()) {
            return true;
        }
        long retryAfter = verdict.retryAfterSeconds();
        response.setStatus(429);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setHeader("Retry-After", String.valueOf(retryAfter));
        response.getWriter().write("{\"code\":429,\"msg\":\"请求过于频繁，请 " + retryAfter + " 秒后再试\"}");
        return false;
    }
}

package com.lumen.exam.web;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 访问者标识：用于会话记忆隔离与限流计数。
 *
 * <p>高考模块按业务要求对外免登录开放，因此这里不依赖平台的登录上下文，按以下优先级取键：</p>
 * <ol>
 *   <li>请求携带的令牌（Authorization / satoken / token 任一 header）→ 摘要后按"人"隔离；</li>
 *   <li>否则退化为 IP + User-Agent 摘要 → 同一浏览器的匿名访客互相隔离。</li>
 * </ol>
 * <p>只取摘要的前 16 位十六进制，既够区分又不把原始凭据落进缓存键。</p>
 */
public final class ExamClientKey {

    private ExamClientKey() {
    }

    /** 取当前请求的访问者标识 */
    public static String of(HttpServletRequest request) {
        String token = firstNonBlank(
            request.getHeader("Authorization"),
            request.getHeader("satoken"),
            request.getHeader("token"));
        if (token != null && token.length() >= 16) {
            return "t" + digest(token);
        }
        String ip = clientIp(request);
        String ua = request.getHeader("User-Agent");
        return "a" + digest(ip + "|" + (ua == null ? "" : ua));
    }

    /** 仅取客户端 IP，用于限流计数（同一出口 IP 共享配额） */
    public static String clientIp(HttpServletRequest request) {
        String[] headers = {"X-Forwarded-For", "X-Real-IP", "Proxy-Client-IP", "WL-Proxy-Client-IP"};
        for (String header : headers) {
            String value = request.getHeader(header);
            if (value != null && !value.isBlank() && !"unknown".equalsIgnoreCase(value)) {
                int comma = value.indexOf(',');
                return (comma > 0 ? value.substring(0, comma) : value).trim();
            }
        }
        return request.getRemoteAddr();
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return null;
    }

    private static String digest(String raw) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                sb.append(String.format("%02x", hash[i]));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 一定存在，兜底不应触发
            return Integer.toHexString(raw.hashCode());
        }
    }
}

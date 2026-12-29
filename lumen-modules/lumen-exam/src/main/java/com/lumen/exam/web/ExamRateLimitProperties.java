package com.lumen.exam.web;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 高考模块匿名接口的限流配置（prefix = exam.rate-limit）。
 *
 * <p>该模块的 /exam/** 按业务要求免登录开放，用来做官网/分享页的高考答疑。
 * 免登录就意味着任何人都能驱动大模型与 PDF 渲染，所以必须在网关之外再有一层应用级配额。</p>
 */
@Component
@ConfigurationProperties(prefix = "exam.rate-limit")
public class ExamRateLimitProperties {

    /** 总开关，压测或内网联调可关闭 */
    private boolean enabled = true;

    /** 每 IP 每分钟允许的"普通"接口次数（组卷、试卷页渲染等） */
    private int perMinute = 30;

    /** 每 IP 每分钟允许的"重"接口次数（/exam/chat 会调用大模型） */
    private int chatPerMinute = 6;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public int getPerMinute() {
        return perMinute;
    }

    public void setPerMinute(int perMinute) {
        this.perMinute = perMinute;
    }

    public int getChatPerMinute() {
        return chatPerMinute;
    }

    public void setChatPerMinute(int chatPerMinute) {
        this.chatPerMinute = chatPerMinute;
    }
}

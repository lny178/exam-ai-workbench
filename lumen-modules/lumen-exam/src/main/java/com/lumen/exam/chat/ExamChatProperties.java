package com.lumen.exam.chat;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 高考模块对话模型配置：兼容任意 OpenAI 协议接口（DeepSeek / Agnes 等）。
 *
 * <p>除三项模型参数外，还承载本模块的成本与安全策略（均可通过 application.yml 的 exam.chat 覆盖）：</p>
 * <ul>
 *   <li>{@code max-concurrent-calls} / {@code queue-wait-seconds}：全局模型并发闸门，匿名流量下的自我保护；</li>
 *   <li>{@code require-evidence}：题库未命中且问题指向具体真题时，是否直接拒答（默认 true，消除幻觉）。</li>
 * </ul>
 */
@Component
@ConfigurationProperties(prefix = "exam.chat")
public class ExamChatProperties {

    /** 例如 https://api.agnes-ai.cn/v1 或 https://api.deepseek.com/v1 */
    private String baseUrl = "https://api.agnes-ai.cn/v1";
    /** 对应接口的 API Key（建议用环境变量注入） */
    private String apiKey = "";
    /** 模型 ID，例如 agnes-3.0-flash / deepseek-flash */
    private String modelName = "agnes-3.0-flash";
    /** 同时在跑的模型调用上限（全局限流） */
    private int maxConcurrentCalls = 8;
    /** 并发打满时，请求最多等待多少秒再快速失败 */
    private int queueWaitSeconds = 3;
    /** 题库没有检索命中时，是否对"具体真题"类提问直接拒答，避免模型编造解析 */
    private boolean requireEvidence = true;
    /**
     * SSE 连接超时（秒）。必须大于 AnswerStreamer 的最坏重试预算
     * （MAX_ATTEMPTS × 单次超时 + 退避 ≈ 181.5s），否则用户会先看到连接中断而不是"请重试"提示。
     */
    private long sseTimeoutSeconds = 210L;
    /**
     * 会话记忆（发给模型的最近 12 条上下文）空闲多久过期，单位分钟。0 或负数表示永不过期，
     * 此时只受 10000 个会话的数量上限约束，按最久未使用淘汰。
     * 注意：这里管的是"临时上下文"，不是聊天记录——记录永久保存在平台的 chat_message 表里。
     */
    private long historyIdleMinutes = 0L;
    /** 每次提问一并带给模型的最近对话条数上限（不含系统提示），默认 12；只影响上下文长度，不影响聊天记录 */
    private int historyMaxMessages = 12;

    public int getHistoryMaxMessages() {
        return historyMaxMessages;
    }

    public void setHistoryMaxMessages(int historyMaxMessages) {
        this.historyMaxMessages = historyMaxMessages;
    }

    public long getHistoryIdleMinutes() {
        return historyIdleMinutes;
    }

    public void setHistoryIdleMinutes(long historyIdleMinutes) {
        this.historyIdleMinutes = historyIdleMinutes;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getApiKey() {
        return apiKey;
    }

    public void setApiKey(String apiKey) {
        this.apiKey = apiKey;
    }

    public String getModelName() {
        return modelName;
    }

    public void setModelName(String modelName) {
        this.modelName = modelName;
    }

    public int getMaxConcurrentCalls() {
        return maxConcurrentCalls;
    }

    public void setMaxConcurrentCalls(int maxConcurrentCalls) {
        this.maxConcurrentCalls = maxConcurrentCalls;
    }

    public int getQueueWaitSeconds() {
        return queueWaitSeconds;
    }

    public void setQueueWaitSeconds(int queueWaitSeconds) {
        this.queueWaitSeconds = queueWaitSeconds;
    }

    public boolean isRequireEvidence() {
        return requireEvidence;
    }

    public void setRequireEvidence(boolean requireEvidence) {
        this.requireEvidence = requireEvidence;
    }

    public long getSseTimeoutSeconds() {
        return sseTimeoutSeconds;
    }

    public void setSseTimeoutSeconds(long sseTimeoutSeconds) {
        this.sseTimeoutSeconds = sseTimeoutSeconds;
    }
}

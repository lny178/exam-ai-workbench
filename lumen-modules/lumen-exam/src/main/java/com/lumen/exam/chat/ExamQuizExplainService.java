package com.lumen.exam.chat;

import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 逐题解析补全：原卷没有附解析的真题（约七成），按需调用模型生成一段讲解，结果缓存复用。
 *
 * <p>只针对已入库的真题做讲解，不改题干、不改标准答案，输出明确标注为「AI 解析」，
 * 与原卷解析区分，避免把模型生成内容当成原卷原文。
 */
@Service
public class ExamQuizExplainService {

    private static final Logger log = LoggerFactory.getLogger(ExamQuizExplainService.class);
    /** 解析文本上限，避免长文撑爆答题卡解析区 */
    private static final int MAX_CHARS = 600;

    private final JdbcTemplate jdbc;
    private final ExamChatProperties properties;
    private final ConcurrentHashMap<String, String> cache = new ConcurrentHashMap<>();
    private volatile ChatModel model;

    public ExamQuizExplainService(JdbcTemplate jdbc, ExamChatProperties properties) {
        this.jdbc = jdbc;
        this.properties = properties;
    }

    public Map<String, Object> explain(Integer year, String subject, Integer questionNo) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (year == null || subject == null || questionNo == null) {
            out.put("success", false);
            out.put("error", "缺少参数");
            return out;
        }
        String key = year + "|" + subject + "|" + questionNo;
        String hit = cache.get(key);
        if (hit != null) {
            out.put("success", true);
            out.put("explanation", hit);
            out.put("source", "ai");
            out.put("cached", true);
            return out;
        }
        if (properties.getApiKey() == null || properties.getApiKey().isBlank()) {
            out.put("success", false);
            out.put("error", "未配置解析模型，无法生成 AI 解析");
            return out;
        }

        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT stem, answer FROM exam_question WHERE exam_year = ? AND subject = ? AND question_no = ? LIMIT 1",
                year, subject, questionNo);
        if (rows.isEmpty()) {
            out.put("success", false);
            out.put("error", "题库中没有这道题");
            return out;
        }
        String stem = String.valueOf(rows.get(0).get("stem") == null ? "" : rows.get(0).get("stem"));
        String answer = String.valueOf(rows.get(0).get("answer") == null ? "" : rows.get(0).get("answer"));
        if (stem.isBlank()) {
            out.put("success", false);
            out.put("error", "这道题题干为空");
            return out;
        }

        String prompt = buildPrompt(year, subject, stem, answer);
        try {
            ChatModel m = this.model;
            if (m == null) {
                synchronized (this) {
                    m = this.model;
                    if (m == null) {
                        m = OpenAiChatModel.builder()
                                .apiKey(properties.getApiKey())
                                .baseUrl(properties.getBaseUrl())
                                .modelName(properties.getModelName())
                                .timeout(Duration.ofSeconds(45))
                                .build();
                        this.model = m;
                    }
                }
            }
            String text = m.chat(prompt);
            String cleaned = clean(text);
            if (cleaned.isBlank()) {
                out.put("success", false);
                out.put("error", "模型没有返回有效解析，请稍后重试");
                return out;
            }
            cache.put(key, cleaned);
            out.put("success", true);
            out.put("explanation", cleaned);
            out.put("source", "ai");
            out.put("cached", false);
            return out;
        }
        catch (Exception e) {
            log.warn("生成 AI 解析失败 {}：{}", key, e.getMessage());
            out.put("success", false);
            out.put("error", "生成解析失败：" + e.getMessage());
            return out;
        }
    }

    private String buildPrompt(Integer year, String subject, String stem, String answer) {
        StringBuilder sb = new StringBuilder();
        sb.append("你是北京高考").append(subject).append("老师。下面是一道 ").append(year)
                .append(" 年北京高考").append(subject).append("真题，请写一段解析，要求：\n")
                .append("1. 直接说明正确答案是「").append(answer).append("」的判断依据，不要罗列题目；\n")
                .append("2. 用两三句话说清关键推理或知识点；\n")
                .append("3. 如有必要，一句话点明其他选项的问题；\n")
                .append("4. 总字数控制在 200 字以内，只输出解析正文，不要寒暄、不要重复题干；\n")
                .append("5. 不要使用 LaTeX 语法（不要出现 $、^、_、\\frac 之类），化学式与同位素写成普通文本，例如 41Ca、CO2、H2O。\n\n")
                .append("【题干】\n").append(stem).append("\n\n")
                .append("【标准答案】").append(answer).append("\n");
        return sb.toString();
    }

    /** 清掉模型偶尔带出的 LaTeX 残留，答题卡解析区是纯文本，展示不了公式环境 */
    private String clean(String text) {
        if (text == null) {
            return "";
        }
        String s = text.trim()
                .replaceAll("^【(?:答案|解析|分析|详解)】", "")
                .replaceAll("\\$+", "")
                .replaceAll("\\\\[a-zA-Z]+\\{([^}]*)\\}", "$1")
                .replaceAll("\\^\\{([^}]*)\\}", "$1")
                .replaceAll("_\\{([^}]*)\\}", "$1")
                .replaceAll("\\^([A-Za-z0-9])", "$1")
                .trim();
        if (s.length() > MAX_CHARS) {
            s = s.substring(0, MAX_CHARS);
        }
        return s;
    }
}

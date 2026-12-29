package com.lumen.exam.analysis;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.lumen.exam.analysis.domain.ExamAnswerRecord;
import com.lumen.exam.analysis.mapper.ExamAnswerRecordMapper;

/**
 * 考生答题数据分析。
 *
 * <p>数据来自判分链路的落库上报：前端整页判分后把每道题的结果报上来，
 * 这里按「人 / 科目 / 年份 / 日期」四个维度做聚合。</p>
 *
 * <p>两个门户共用同一套统计口径，只是范围不同：
 * 用户端看自己（按 owner_key 过滤），管理端看全站（不加过滤）。</p>
 */
@Service
public class ExamAnalysisService {

    private static final Logger log = LoggerFactory.getLogger(ExamAnalysisService.class);

    /** 题量低于这个数的科目不进「薄弱科目」——一两道题的正确率没有统计意义 */
    private static final int MIN_SAMPLE_FOR_WEAKEST = 3;

    private final ExamAnswerRecordMapper mapper;

    public ExamAnalysisService(ExamAnswerRecordMapper mapper) {
        this.mapper = mapper;
    }

    /**
     * 上报一批判分结果。
     *
     * @param ownerKey 访问者标识，为空直接拒绝（不能把匿名数据混进某个人的档案）
     * @param items    前端判分卡的记录，字段名与前端 AnswerRecord 对齐
     * @return 实际写入条数
     */
    public int report(String ownerKey, List<Map<String, Object>> items) {
        if (ownerKey == null || ownerKey.isBlank() || items == null || items.isEmpty()) {
            return 0;
        }
        LocalDate today = LocalDate.now();
        int saved = 0;
        for (Map<String, Object> item : items) {
            try {
                ExamAnswerRecord row = new ExamAnswerRecord();
                row.setOwnerKey(ownerKey);
                row.setExamYear(toInt(item.get("year"), 0));
                row.setSubject(str(item.get("subject")));
                row.setQuestionNo(toInt(item.get("no"), 0));
                row.setStudentAnswer(str(item.get("studentAnswer")));
                row.setCorrectAnswer(str(item.get("correctAnswer")));

                String status = str(item.get("status"));
                boolean correct = "correct".equalsIgnoreCase(status);
                row.setIsCorrect(correct ? 1 : 0);
                row.setScore(toDecimal(item.get("score")));
                row.setFullScore(toDecimal(item.get("fullScore")));
                row.setAnswerDate(today);

                if (row.getExamYear() <= 0 || row.getQuestionNo() <= 0 || row.getSubject().isBlank()) {
                    continue;
                }
                mapper.upsert(row);
                saved++;
            } catch (Exception e) {
                // 单条脏数据不能影响整页上报
                log.warn("答题记录写入失败：{}", e.toString());
            }
        }
        log.info("答题记录上报：owner={} 收到 {} 条，写入 {} 条", mask(ownerKey), items.size(), saved);
        return saved;
    }

    /** 个人分析：总体正确率 + 科目分布 + 年份分布 + 最近趋势 + 薄弱科目 */
    public Map<String, Object> personal(String ownerKey, int days) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (ownerKey == null || ownerKey.isBlank()) {
            return emptyResult(out);
        }
        Map<String, Object> summary = mapper.summaryByOwner(ownerKey);
        fillSummary(out, summary, false);

        List<Map<String, Object>> subjects = mapper.subjectStatsByOwner(ownerKey);
        out.put("subjects", decorate(subjects, false));
        out.put("years", decorate(mapper.yearStatsByOwner(ownerKey), false));

        LocalDate since = LocalDate.now().minusDays(Math.max(1, days) - 1L);
        out.put("daily", decorate(mapper.dailyStatsByOwner(ownerKey, since), false));
        out.put("weakest", weakest(out.get("subjects")));
        return out;
    }

    /** 全站分析：答题人数 + 总体正确率 + 科目分布 + 趋势，供管理端看学情 */
    public Map<String, Object> overview(int days) {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> summary = mapper.globalSummary();
        fillSummary(out, summary, true);

        List<Map<String, Object>> subjects = mapper.globalSubjectStats();
        out.put("subjects", decorate(subjects, true));
        out.put("years", decorate(mapper.globalYearStats(), false));

        LocalDate since = LocalDate.now().minusDays(Math.max(1, days) - 1L);
        out.put("daily", decorate(mapper.globalDailyStats(since), true));
        out.put("weakest", weakest(out.get("subjects")));
        return out;
    }

    // ---------- 组装 ----------

    private void fillSummary(Map<String, Object> out, Map<String, Object> raw, boolean withOwnerCount) {
        long total = toLong(raw == null ? null : raw.get("total"));
        long correct = toLong(raw == null ? null : raw.get("correct_count"));
        BigDecimal totalScore = toDecimal(raw == null ? null : raw.get("total_score"));
        BigDecimal fullScore = toDecimal(raw == null ? null : raw.get("full_score"));

        out.put("totalQuestions", total);
        out.put("correctQuestions", correct);
        out.put("accuracy", percent(correct, total));
        out.put("totalScore", strip(totalScore));
        out.put("fullScore", strip(fullScore));
        out.put("scoreRate", fullScore.signum() > 0
                ? totalScore.multiply(BigDecimal.valueOf(100)).divide(fullScore, 1, RoundingMode.HALF_UP)
                : BigDecimal.ZERO);
        if (withOwnerCount) {
            out.put("ownerCount", toLong(raw == null ? null : raw.get("owner_count")));
        }
    }

    private List<Map<String, Object>> decorate(List<Map<String, Object>> rows, boolean withOwnerCount) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (rows == null) {
            return out;
        }
        for (Map<String, Object> row : rows) {
            long total = toLong(row.get("total"));
            long correct = toLong(row.get("correct_count"));
            Map<String, Object> item = new LinkedHashMap<>();
            Object date = row.get("answer_date");
            if (date != null) {
                item.put("date", String.valueOf(date));
            }
            else if (row.get("subject") != null) {
                item.put("subject", String.valueOf(row.get("subject")));
            }
            else if (row.get("exam_year") != null) {
                item.put("year", toLong(row.get("exam_year")));
            }
            item.put("total", total);
            item.put("correct", correct);
            item.put("accuracy", percent(correct, total));
            if (withOwnerCount) {
                item.put("ownerCount", toLong(row.get("owner_count")));
            }
            out.add(item);
        }
        return out;
    }

    /** 正确率最低、且样本量够的科目；没有够样本的科目就返回 null */
    @SuppressWarnings("unchecked")
    private Map<String, Object> weakest(Object subjects) {
        if (!(subjects instanceof List<?> list) || list.isEmpty()) {
            return null;
        }
        Map<String, Object> worst = null;
        BigDecimal worstAccuracy = null;
        for (Object raw : list) {
            if (!(raw instanceof Map<?, ?> item)) {
                continue;
            }
            long total = toLong(item.get("total"));
            if (total < MIN_SAMPLE_FOR_WEAKEST) {
                continue;
            }
            BigDecimal accuracy = (BigDecimal) item.get("accuracy");
            if (worstAccuracy == null || accuracy.compareTo(worstAccuracy) < 0) {
                worstAccuracy = accuracy;
                worst = (Map<String, Object>) item;
            }
        }
        return worst;
    }

    private Map<String, Object> emptyResult(Map<String, Object> out) {
        out.put("totalQuestions", 0);
        out.put("correctQuestions", 0);
        out.put("accuracy", BigDecimal.ZERO);
        out.put("totalScore", BigDecimal.ZERO);
        out.put("fullScore", BigDecimal.ZERO);
        out.put("scoreRate", BigDecimal.ZERO);
        out.put("subjects", List.of());
        out.put("years", List.of());
        out.put("daily", List.of());
        out.put("weakest", null);
        return out;
    }

    // ---------- 类型转换 ----------

    private static BigDecimal percent(long numerator, long denominator) {
        if (denominator <= 0) {
            return BigDecimal.ZERO;
        }
        return BigDecimal.valueOf(numerator)
                .multiply(BigDecimal.valueOf(100))
                .divide(BigDecimal.valueOf(denominator), 1, RoundingMode.HALF_UP);
    }

    private static BigDecimal strip(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value.setScale(1, RoundingMode.HALF_UP);
    }

    private static long toLong(Object value) {
        if (value == null) {
            return 0L;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    private static int toInt(Object value, int fallback) {
        long parsed = toLong(value);
        return parsed == 0 && value != null && !"0".equals(String.valueOf(value).trim()) ? fallback : (int) parsed;
    }

    private static BigDecimal toDecimal(Object value) {
        if (value == null) {
            return BigDecimal.ZERO;
        }
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        if (value instanceof Number number) {
            return BigDecimal.valueOf(number.doubleValue());
        }
        try {
            return new BigDecimal(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return BigDecimal.ZERO;
        }
    }

    private static String str(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    /** 日志里不落完整访问者标识，避免把 IP 摘要写进日志 */
    private static String mask(String key) {
        if (key == null || key.length() <= 8) {
            return "***";
        }
        return key.substring(0, 6) + "***";
    }
}

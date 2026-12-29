package com.lumen.exam.chat;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 整页/整组题目解析：优先按「年份 + 科目（含文理归一化）+ 题号」精确定位原卷，
 * 识别文字比对只作为兜底；定位后从 exam_question 取出全部题目原文与标准答案，
 * 交给大模型一次性输出「整体分析 + 逐题解析（全覆盖）」，并下发完整题卡供前端判分。
 */
@Service
public class ExamPageSolveService {

    private static final Pattern GENERIC_INSTRUCTION = Pattern.compile(
            "(阅读下面|阅读下列|阅读短文|根据短文|从每题所给|从每小题所给|选出最佳选项|答题卡|将该项涂黑|在每小题|四个选项中|最佳选项|填写在|注意事项|绝密|启封|启用前|本试卷共|满分|考试用时)");
    private static final Pattern ANSWER_PREFIX = Pattern.compile("^\\s*(\\d{1,3})\\s*[.、．]\\s*");
    private static final Pattern SINGLE_LETTER = Pattern.compile("^[A-Da-d]$");
    private static final Pattern YEAR_PATTERN = Pattern.compile("(20\\d{2})");
    private static final Pattern SCORE_PATTERN = Pattern.compile("[（(]\\s*(\\d+(?:\\.\\d+)?)\\s*分\\s*[)）]");
    private static final Pattern OPTION_MARK = Pattern.compile("(?<![A-Za-z0-9])([A-D])\\s*[.、．]\\s*");
    /** 填空/解答题答案字段存的是整段解析，提取「故答案为：X」中的简洁结果供题卡展示 */
    private static final Pattern FINAL_ANSWER = Pattern.compile("故答案为[：:]\\s*([^。\\n；;]{1,60})");
    /** 卷面题区描述，如「一、选择题共 8 小题」；识图输出被截断时用于补全该区全部题号 */
    private static final Pattern SECTION_COUNT = Pattern.compile(
            "[一二三四五六七八九十]\\s*[、.．]\\s*[^，。；;]{0,12}?\\s*共\\s*(\\d{1,2})\\s*小题");
    private static final int MAX_QUESTIONS = 40;
    private static final int DEFAULT_PAGE_QUESTIONS = 12;
    private static final int MAX_TEXT_CHARS = 6000;

    private static final String SYSTEM_PROMPT = "你是北京高考真题解析老师。题目原文与标准答案全部来自真题库，必须严格使用给定的标准答案，"
            + "不得修改答案、不得编造题目。解析要结合原文句子或选项中的具体内容，语言精炼、条理清晰。";

    private final JdbcTemplate jdbcTemplate;
    private final AnswerStreamer answerStreamer;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public ExamPageSolveService(JdbcTemplate jdbcTemplate, AnswerStreamer answerStreamer) {
        this.jdbcTemplate = jdbcTemplate;
        this.answerStreamer = answerStreamer;
    }

    public void solve(String text, String yearHint, String subjectHint, List<Integer> questionNos, ExamChatService.EventSink sink) {
        try {
            String cleaned = text == null ? "" : text.replaceAll("\\s+", " ").trim();
            if (cleaned.isEmpty() && (yearHint == null || yearHint.isBlank()) && (subjectHint == null || subjectHint.isBlank())) {
                emitTokens(sink, "没有识别到题目文字，请重新上传更清晰的照片或 PDF。");
                sink.onComplete();
                return;
            }

            PaperMatch match = locatePaper(buildCandidates(cleaned), yearHint, subjectHint, cleaned);
            if (match == null) {
                emitTokens(sink, "没有在真题库中定位到这张图片对应的试卷。可能是文字太少、太模糊或该试卷未收录；可以补充年份/科目/题号后再试，或换一张更清晰的图片。");
                sink.onComplete();
                return;
            }

            List<Integer> effectiveNos = expandQuestionNos(questionNos, cleaned);
            List<QuestionRow> rows = loadQuestions(match, effectiveNos);
            if (rows.isEmpty()) {
                emitTokens(sink, "已匹配到 " + match.year() + " 年北京 " + match.subject() + " 卷，但没有定位到题目。");
                sink.onComplete();
                return;
            }

            // 1. 先下发定位结果与每题完整题卡（确定性数据，不经过大模型），供前端逐题判分
            List<Map<String, Object>> answerList = new ArrayList<>();
            for (QuestionRow row : rows) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("no", row.no());
                item.put("answer", row.answerText());
                item.put("answerLetter", row.answerLetter());
                item.put("stemText", row.stem());
                item.put("options", parseOptions(row.stem()));
                item.put("fullScore", extractFullScore(row.stem()));
                item.put("source", match.year() + "_北京_" + match.subject());
                answerList.add(item);
            }
            Map<String, Object> matchPayload = new LinkedHashMap<>();
            matchPayload.put("year", match.year());
            matchPayload.put("subject", match.subject());
            matchPayload.put("questions", answerList);
            sink.onEvent("paper_match", objectMapper.writeValueAsString(matchPayload));

            // 2. 组装 prompt：共用材料只放一次，逐题给出题目与标准答案
            String shared = commonPrefix(rows);
            String sharedText = shared.length() >= 30 ? shared : "";
            StringBuilder qa = new StringBuilder();
            for (QuestionRow row : rows) {
                String specific = row.stem();
                if (!sharedText.isEmpty() && specific.startsWith(sharedText)) {
                    specific = specific.substring(sharedText.length());
                }
                specific = specific.trim();
                if (specific.isEmpty()) {
                    specific = "(见共用材料第 " + row.no() + " 处)";
                }
                if (specific.length() > 900) {
                    specific = specific.substring(0, 900) + "…";
                }
                qa.append("第 ").append(row.no()).append(" 题题目：").append(specific).append('\n');
                qa.append("标准答案：").append(row.answerText()).append("\n\n");
            }

            String userPrompt = "下面是一份北京高考真题（" + match.year() + " 年北京 " + match.subject() + "）中同一材料下的一组题目，共 "
                    + rows.size() + " 题。题目与标准答案均来自真题库，请严格使用给定的标准答案。\n\n"
                    + (sharedText.isEmpty() ? "" : "【共用材料】\n" + truncate(sharedText, MAX_TEXT_CHARS) + "\n\n")
                    + "【逐题题目与标准答案】\n" + truncate(qa.toString(), MAX_TEXT_CHARS) + "\n"
                    + "请严格按以下 Markdown 结构输出（除这两节外不要输出其他内容，不要用代码块包裹）：\n"
                    + "## 整体分析\n"
                    + "（3—5 句：材料主题与体裁、本题组考查重点、最易错的 1—2 处、一句学习建议）\n\n"
                    + "## 逐题解析\n"
                    + "1. **答案 B**。解析：……\n"
                    + "2. ……\n"
                    + "要求：按题号顺序把全部 " + rows.size() + " 道题逐题写出，一题都不能少、不能合并；每题解析 1—3 句，"
                    + "必须结合题干或选项中的具体词句说明依据；答案必须与给定标准答案完全一致；不要编造题目或答案。";

            List<ChatMessage> messages = List.of(SystemMessage.from(SYSTEM_PROMPT), UserMessage.from(userPrompt));
            streamAnswer(messages, sink, new boolean[] {false}, new int[] {0});
        } catch (Exception e) {
            sink.onError(e);
        }
    }

    /** 流式生成；上游模型偶发 502 且尚未输出任何 token 时自动重试一次，避免整页解析直接报错 */
    private void streamAnswer(List<ChatMessage> messages, ExamChatService.EventSink sink, boolean[] emitted, int[] attempts) {
        answerStreamer.stream(messages, new AnswerStreamer.Callback() {
            @Override
            public void onToken(String token) {
                if (token != null && !token.isEmpty()) {
                    emitted[0] = true;
                    emitTokens(sink, token);
                }
            }

            @Override
            public void onComplete() {
                sink.onComplete();
            }

            @Override
            public void onError(Throwable error) {
                if (!emitted[0] && attempts[0] < 1) {
                    attempts[0]++;
                    streamAnswer(messages, sink, emitted, attempts);
                    return;
                }
                sink.onError(error);
            }
        });
    }

    /** 从识别文本中提取可用于 SQL LIKE 的候选片段（优先去掉通用说明句后的首句） */
    private List<String> buildCandidates(String cleaned) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        String[] sentences = cleaned.split("(?<=[。！？!?])|(?<=[.!?])\\s+");
        for (String sentence : sentences) {
            String s = sentence.trim();
            if (s.length() < 10 || GENERIC_INSTRUCTION.matcher(s).find()) {
                continue;
            }
            out.add(cleanSnippet(s.length() > 48 ? s.substring(0, 48) : s));
            if (out.size() >= 6) {
                break;
            }
        }
        // 兜底：整段滑窗
        if (out.isEmpty() || out.iterator().next().length() < 8) {
            int len = cleaned.length();
            for (int i = 0; i < len && out.size() < 22; i += 18) {
                out.add(cleanSnippet(cleaned.substring(i, Math.min(len, i + 26))));
            }
        }
        return new ArrayList<>(out);
    }

    private String cleanSnippet(String snippet) {
        return snippet.replace("%", "").replace("_", " ").trim();
    }

    /**
     * 结构化优先定位：用年份 + 科目（含数学文/数学理归一化）直接查库，
     * 不再依赖 OCR 对数学符号的逐字还原；年份缺失时才从识别文本里兜底提取。
     */
    private PaperMatch locateByStructure(String yearHint, String subjectHint, String cleaned) {
        String year = extractYear(yearHint);
        if (year == null) {
            year = extractYear(cleaned);
        }
        if (year == null) {
            return null;
        }
        List<String> subjects = subjectCandidates(subjectHint, cleaned);
        String sql = "SELECT exam_year, subject, COUNT(*) AS c FROM exam_question WHERE exam_year = ?"
                + (subjects.isEmpty() ? "" : " AND subject IN (" + placeholders(subjects.size()) + ")")
                + " GROUP BY exam_year, subject ORDER BY c DESC, subject ASC";
        List<Object> params = new ArrayList<>();
        params.add(Integer.parseInt(year));
        params.addAll(subjects);
        List<PaperMatch> found = jdbcTemplate.query(sql,
                (rs, i) -> new PaperMatch(rs.getInt("exam_year"), rs.getString("subject"), null, null),
                params.toArray());
        if (found.isEmpty()) {
            return null;
        }
        if (found.size() == 1) {
            return found.get(0);
        }
        // 同一年同时命中数学文/数学理：先用卷头「数学（文）/数学（理）」判定，再按题干片段打分消歧
        String explicit = explicitWenLi(cleaned);
        if (explicit != null) {
            for (PaperMatch candidate : found) {
                if (candidate.subject().endsWith(explicit)) {
                    return candidate;
                }
            }
        }
        if (!cleaned.isEmpty()) {
            PaperMatch best = null;
            int bestScore = -1;
            for (PaperMatch candidate : found) {
                int score = scoreCandidate(candidate, cleaned);
                if (score > bestScore) {
                    bestScore = score;
                    best = candidate;
                }
            }
            if (best != null && bestScore > 0) {
                return best;
            }
        }
        return found.get(0);
    }

    private PaperMatch locatePaper(List<String> candidates, String yearHint, String subjectHint, String cleaned) {
        PaperMatch structured = locateByStructure(yearHint, subjectHint, cleaned);
        if (structured != null) {
            return structured;
        }
        boolean hasSubject = subjectHint != null && !subjectHint.isBlank();
        // 结构化未命中时，再按识别文字逐句 LIKE 比对；先带科目过滤，查不到再放宽
        for (int attempt = 0; attempt < (hasSubject ? 2 : 1); attempt++) {
            boolean useSubject = hasSubject && attempt == 0;
            String sql = "SELECT exam_year, subject, COUNT(*) AS c FROM exam_question WHERE stem LIKE ?"
                    + (useSubject ? " AND subject = ?" : "")
                    + " GROUP BY exam_year, subject ORDER BY c DESC, exam_year DESC LIMIT 1";
            for (String candidate : candidates) {
                if (candidate.length() < 6) {
                    continue;
                }
                List<PaperMatch> found = jdbcTemplate.query(sql,
                        (rs, i) -> new PaperMatch(rs.getInt("exam_year"), rs.getString("subject"), candidate, null),
                        useSubject ? new Object[] {"%" + candidate + "%", subjectHint.trim()} : new Object[] {"%" + candidate + "%"});
                if (!found.isEmpty()) {
                    return found.get(0);
                }
            }
        }
        // 最后一层兜底：去掉空白/标点/全角差异后再做子串比对。
        // OCR 出来的文字和题库原文在空格、标点、公式符号上几乎不可能逐字一致，直接 LIKE 会大量漏匹配。
        return locateByFuzzy(cleaned);
    }

    /** 只保留中日韩汉字、字母、数字，并统一全角半角与大小写，用于跨 OCR 噪声的比对 */
    private static String normalize(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(text.length());
        for (char raw : text.toCharArray()) {
            char c = raw;
            if (c >= 0xFF01 && c <= 0xFF5E) {
                c = (char) (c - 0xFEE0);
            }
            if (Character.isLetterOrDigit(c)) {
                sb.append(Character.toLowerCase(c));
            }
        }
        return sb.toString();
    }

    /**
     * 模糊定位：把 OCR 文本和题干都归一化成「只有汉字/字母/数字」的串，再用双字组重合率打分。
     * OCR 会丢字、多字、把公式符号整段丢掉，逐字子串比对太脆；双字组重合率能容忍这些差异。
     * 多题命中要求至少 2 道题入池，单题命中要求重合率够高，避免乱匹配。
     */
    private PaperMatch locateByFuzzy(String cleaned) {
        String norm = normalize(cleaned);
        if (norm.length() < 12) {
            return null;
        }
        Set<String> target = bigrams(norm);
        if (target.isEmpty()) {
            return null;
        }
        Map<String, Integer> hitCount = new HashMap<>();
        Map<String, Double> ratio = new HashMap<>();
        Map<String, List<Integer>> nosByKey = new HashMap<>();
        jdbcTemplate.query("SELECT exam_year, subject, question_no, stem FROM exam_question WHERE stem IS NOT NULL",
                rs -> {
                    String stem = normalize(rs.getString("stem"));
                    if (stem.length() < 10) {
                        return;
                    }
                    Set<String> stemGrams = bigrams(stem);
                    int inter = 0;
                    for (String g : target) {
                        if (stemGrams.contains(g)) {
                            inter++;
                        }
                    }
                    double r = inter / (double) target.size();
                    if (r < 0.45) {
                        return;
                    }
                    String key = rs.getInt("exam_year") + "|" + rs.getString("subject");
                    hitCount.merge(key, 1, Integer::sum);
                    ratio.merge(key, r, Math::max);
                    nosByKey.computeIfAbsent(key, k -> new ArrayList<>()).add(rs.getInt("question_no"));
                });

        String bestKey = null;
        int bestHits = 0;
        double bestRatio = 0;
        for (Map.Entry<String, Integer> e : hitCount.entrySet()) {
            int h = e.getValue();
            double r = ratio.getOrDefault(e.getKey(), 0d);
            if (h > bestHits || (h == bestHits && r > bestRatio)) {
                bestHits = h;
                bestRatio = r;
                bestKey = e.getKey();
            }
        }
        if (bestKey == null) {
            return null;
        }
        // 整页拍照会有多道题入池；只拍一道题时命中数只能是 1，此时靠重合率兜底
        boolean credible = bestHits >= 2 || bestRatio >= 0.55;
        if (!credible) {
            return null;
        }
        String[] parts = bestKey.split("\\|");
        List<Integer> nos = nosByKey.getOrDefault(bestKey, List.of()).stream().distinct().sorted().toList();
        return new PaperMatch(Integer.parseInt(parts[0]), parts[1], null, nos);
    }

    private static Set<String> bigrams(String s) {
        Set<String> out = new HashSet<>();
        for (int i = 0; i + 2 <= s.length(); i++) {
            out.add(s.substring(i, i + 2));
        }
        return out;
    }

    private String extractYear(String raw) {
        if (raw == null) {
            return null;
        }
        Matcher m = YEAR_PATTERN.matcher(raw);
        return m.find() ? m.group(1) : null;
    }

    /** 2017—2019 只有「数学文/数学理」，2020 起是「数学」；统一映射到库内真实科目名 */
    private List<String> subjectCandidates(String subjectHint, String cleaned) {
        String hint = subjectHint == null ? "" : subjectHint.trim();
        if (hint.isEmpty()) {
            hint = cleaned;
        }
        if (hint.contains("数学文") || hint.contains("文科数学") || hint.contains("数学（文）") || hint.contains("数学(文)")) {
            return List.of("数学文");
        }
        if (hint.contains("数学理") || hint.contains("理科数学") || hint.contains("数学（理）") || hint.contains("数学(理)")) {
            return List.of("数学理");
        }
        if (hint.contains("数学")) {
            return List.of("数学", "数学文", "数学理");
        }
        if (hint.contains("文综")) {
            return List.of("文综");
        }
        if (hint.contains("理综")) {
            return List.of("理综");
        }
        for (String subject : List.of("语文", "英语", "物理", "化学", "生物", "政治", "历史", "地理")) {
            if (hint.contains(subject)) {
                return List.of(subject);
            }
        }
        return hint.isEmpty() ? List.of() : List.of(hint);
    }

    /** 卷头常见写法：数学（文）（北京卷）/ 数学（理）（北京卷） */
    private String explicitWenLi(String cleaned) {
        String normalized = cleaned.replace(" ", "").replace("(", "（").replace(")", "）");
        if (normalized.contains("数学（文）") || normalized.contains("文科数学")) {
            return "文";
        }
        if (normalized.contains("数学（理）") || normalized.contains("理科数学")) {
            return "理";
        }
        return null;
    }

    private int scoreCandidate(PaperMatch candidate, String cleaned) {
        List<QuestionRow> rows = jdbcTemplate.query(
                "SELECT question_no, stem, answer FROM exam_question WHERE exam_year = ? AND subject = ? ORDER BY question_no LIMIT 8",
                (rs, i) -> QuestionRow.of(rs.getInt("question_no"), rs.getString("stem"), rs.getString("answer")),
                candidate.year(), candidate.subject());
        String text = cleaned.replaceAll("[\\s\\p{Punct}]+", "");
        int score = 0;
        for (QuestionRow row : rows) {
            String stem = row.stem().replaceAll("[\\s\\p{Punct}]+", "");
            for (int i = 0; i + 8 <= stem.length(); i += 4) {
                if (text.contains(stem.substring(i, i + 8))) {
                    score++;
                }
            }
        }
        return score;
    }

    private String placeholders(int count) {
        return String.join(",", java.util.Collections.nCopies(count, "?"));
    }

    /**
     * 识图模型可能因输出长度限制只列出半页题号；若识别文字含「一、选择题共 8 小题」这类题区结构，
     * 就把识别到的题号所在题区整体补齐，避免整页只判前几题。
     */
    private List<Integer> expandQuestionNos(List<Integer> questionNos, String cleaned) {
        LinkedHashSet<Integer> out = new LinkedHashSet<>();
        if (questionNos != null) {
            for (Integer no : questionNos) {
                if (no != null && no > 0 && no <= 200) {
                    out.add(no);
                }
            }
        }
        Matcher matcher = SECTION_COUNT.matcher(cleaned == null ? "" : cleaned);
        List<Integer> counts = new ArrayList<>();
        while (matcher.find() && counts.size() < 8) {
            counts.add(Integer.parseInt(matcher.group(1)));
        }
        int start = 1;
        for (int count : counts) {
            int end = start + count - 1;
            boolean hit = false;
            for (Integer no : out) {
                if (no >= start && no <= end) {
                    hit = true;
                    break;
                }
            }
            if (hit) {
                for (int no = start; no <= end && no <= MAX_QUESTIONS; no++) {
                    out.add(no);
                }
            }
            start = end + 1;
        }
        return new ArrayList<>(out).stream().sorted().limit(MAX_QUESTIONS).toList();
    }

    private List<QuestionRow> loadQuestions(PaperMatch match, List<Integer> questionNos) {
        List<QuestionRow> rows;
        if (match.snippet() == null) {
            // 结构化命中：直接按年份+科目取原卷试题，题号追问时按题号过滤
            rows = jdbcTemplate.query(
                    "SELECT question_no, stem, answer FROM exam_question WHERE exam_year = ? AND subject = ? ORDER BY question_no LIMIT "
                            + (MAX_QUESTIONS * 2),
                    (rs, i) -> QuestionRow.of(rs.getInt("question_no"), rs.getString("stem"), rs.getString("answer")),
                    match.year(), match.subject());
        } else {
            rows = jdbcTemplate.query(
                    "SELECT question_no, stem, answer FROM exam_question WHERE exam_year = ? AND subject = ? AND stem LIKE ? ORDER BY question_no LIMIT "
                            + (MAX_QUESTIONS * 2),
                    (rs, i) -> QuestionRow.of(rs.getInt("question_no"), rs.getString("stem"), rs.getString("answer")),
                    match.year(), match.subject(), "%" + match.snippet() + "%");
        }

        if (rows.isEmpty() && questionNos != null && !questionNos.isEmpty()) {
            String in = String.join(",", questionNos.stream().limit(MAX_QUESTIONS).map(String::valueOf).toList());
            rows = jdbcTemplate.query(
                    "SELECT question_no, stem, answer FROM exam_question WHERE exam_year = ? AND subject = ? AND question_no IN ("
                            + in + ") ORDER BY question_no LIMIT " + MAX_QUESTIONS,
                    (rs, i) -> QuestionRow.of(rs.getInt("question_no"),
                            rs.getString("stem") == null ? "" : rs.getString("stem").trim(), rs.getString("answer")),
                    match.year(), match.subject());
        }

        if (rows.isEmpty()) {
            return rows;
        }
        // 模糊定位时带了精确命中的题号：只出这几题，避免拍一道题把整页十来道题都塞进来
        if (match.nos() != null && !match.nos().isEmpty()) {
            List<Integer> hitNos = match.nos();
            List<QuestionRow> filtered = rows.stream().filter(row -> hitNos.contains(row.no())).toList();
            if (!filtered.isEmpty()) {
                return filtered.size() > MAX_QUESTIONS ? filtered.subList(0, MAX_QUESTIONS) : filtered;
            }
        }
        if (questionNos != null && !questionNos.isEmpty()) {
            List<QuestionRow> filtered = rows.stream().filter(row -> questionNos.contains(row.no())).toList();
            if (!filtered.isEmpty()) {
                rows = filtered;
            }
        } else if (match.snippet() == null && rows.size() > DEFAULT_PAGE_QUESTIONS) {
            // 没有识别到题号时按一页常见题量取前若干题，避免把整卷几十题都塞进一页分析
            rows = rows.subList(0, DEFAULT_PAGE_QUESTIONS);
        }
        return rows.size() > MAX_QUESTIONS ? rows.subList(0, MAX_QUESTIONS) : rows;
    }

    /** 提取选择题 A/B/C/D 选项，供前端确定性判分与展示 */
    private List<Map<String, String>> parseOptions(String stem) {
        List<Map<String, String>> options = new ArrayList<>();
        Matcher m = OPTION_MARK.matcher(stem == null ? "" : stem);
        List<int[]> marks = new ArrayList<>();
        int expect = 'A';
        while (m.find() && marks.size() < 4) {
            if (m.group(1).charAt(0) == expect) {
                marks.add(new int[] {expect, m.start(), m.end()});
                expect++;
            }
        }
        if (marks.size() == 4) {
            String body = stem;
            for (int i = 0; i < 4; i++) {
                String label = String.valueOf((char) marks.get(i)[0]);
                int from = marks.get(i)[2];
                int to = i < 3 ? marks.get(i + 1)[1] : body.length();
                String text = body.substring(from, to).replaceAll("\\s+", " ").trim();
                options.add(Map.of("label", label, "text", text));
            }
        }
        return options;
    }

    private double extractFullScore(String stem) {
        Matcher m = SCORE_PATTERN.matcher(stem == null ? "" : stem);
        return m.find() ? Double.parseDouble(m.group(1)) : 0;
    }

    /** 多题共用一段材料（如完形填空短文、阅读理解原文）时，取各题题干的最长公共前缀作为【共用材料】 */
    private String commonPrefix(List<QuestionRow> rows) {
        if (rows.size() < 2) {
            return "";
        }
        String first = rows.get(0).stem();
        int end = first.length();
        for (int k = 1; k < rows.size(); k++) {
            String other = rows.get(k).stem();
            end = Math.min(end, other.length());
            int i = 0;
            while (i < end && first.charAt(i) == other.charAt(i)) {
                i++;
            }
            end = i;
            if (end < 20) {
                return "";
            }
        }
        return first.substring(0, end).trim();
    }

    private String truncate(String text, int max) {
        if (text == null || text.length() <= max) {
            return text == null ? "" : text;
        }
        return text.substring(0, max) + "…";
    }

    private void emitTokens(ExamChatService.EventSink sink, String text) {
        try {
            sink.onEvent(null, objectMapper.writeValueAsString(text));
        } catch (Exception e) {
            sink.onEvent(null, "\"" + text.replace("\"", "\\\"").replace("\n", "\\n") + "\"");
        }
    }

    private record PaperMatch(int year, String subject, String snippet, List<Integer> nos) {
    }

    private record QuestionRow(int no, String stem, String answerText, String answerLetter) {
        static QuestionRow of(int no, String stem, String rawAnswer) {
            String raw = rawAnswer == null ? "" : rawAnswer.trim();
            Matcher matcher = ANSWER_PREFIX.matcher(raw);
            if (matcher.find()) {
                raw = raw.substring(matcher.end()).trim();
            }
            if (raw.contains("【解答】") || raw.contains("【分析】")) {
                Matcher finalAnswer = FINAL_ANSWER.matcher(raw);
                if (finalAnswer.find()) {
                    String extracted = finalAnswer.group(1).replaceAll("^\\s*\\d+\\s*/\\s*\\d+\\s*", "").replaceAll("[.．。\\s]+$", "").trim();
                    if (!extracted.isEmpty()) {
                        raw = extracted;
                    }
                }
            }
            String letter = null;
            if (SINGLE_LETTER.matcher(raw).matches()) {
                letter = raw.toUpperCase();
            }
            if (raw.length() > 120) {
                raw = raw.substring(0, 120) + "…";
            }
            if (raw.isEmpty()) {
                raw = "见解析";
            }
            return new QuestionRow(no, stem, raw, letter);
        }
    }
}

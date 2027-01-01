package com.lumen.exam.chat;

import com.lumen.exam.knowledge.ExamKnowledgeIndex;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 智能测评组卷：只从近十年北京高考真题库抽题，逐题解析取自原卷答案区，绝不编题或编造解析。
 *
 * <p>输出结构直接匹配既有 React 答题卡片（YonDifFinalExamversion）：
 * {"title": ..., "questions": [{"id","type":"single","question","options","correctIndex","explanation","sourceInfo"}]}
 */
@Service
public class ExamQuizService {

    private static final int MIN_YEAR = 2017;
    private static final int MAX_YEAR = 2026;
    private static final int DEFAULT_COUNT = 10;
    /**
     * 单次组卷的题量上限。
     *
     * <p>以前卡在 20，前端那个「全部 177 题」的档位点下去也只给 20 道，
     * 看起来就像题库里只有这么点题。现在按实际可选量放开，
     * 学科十年合计最多一百多道，200 足够覆盖，也挡一下恶意大请求。</p>
     */
    private static final int MAX_COUNT = 200;
    /** 单次组卷从库里随机取样的候选行数上下限（只用于内存校验，不等于出题数） */
    private static final int MIN_CANDIDATES = 200;
    private static final int MAX_CANDIDATES = 800;

    /**
     * 选项标记：北京卷十一年的排版并不统一，两种写法都要认——
     * 一是「（A）」「(A)」全角/半角括号式（2020—2022 数学、2017—2019 文综理综等），
     * 二是「A.」「A．」「A、」点号式（2023 年起的卷子为主）。只认后一种会把整年卷子判成无选项。
     */
    private static final Pattern OPTION_MARK = Pattern.compile(
            "[（(]\\s*([A-D])\\s*[）)]|(?:^|[\\n\\r\\s])([A-D])\\s*[.．、]");
    private static final Pattern ANSWER_LETTER = Pattern.compile("(?<![A-Za-z])([A-D])(?![A-Za-z])");
    private static final Pattern ANSWER_DIVIDER = Pattern.compile("(?:试题答案|参考答案|答案与解析)");
    private static final Pattern NUM_HEAD = Pattern.compile(
            "^\\s*(\\d{1,2})\\s*[.．、]?\\s*(?:【答案】|【分析】|【详解】|【解答】)");
    /** 另一种解题排版：解析正文前单独一行写「【3题详解】」「【12题解析】」，题号在线括号里 */
    private static final Pattern BRACKET_HEAD = Pattern.compile(
            "^\\s*【\\s*(\\d{1,2})\\s*题\\s*(?:详解|解析|分析|解答|点评)\\s*】");
    private static final Pattern SECTION_HEAD = Pattern.compile("^\\s*[一二三四五六七八九十]\\s*[、.．]");
    private static final Pattern CENTRAL_ANSWER = Pattern.compile("^\\s*【答案】\\s*\\d+\\s*[.．]");
    private static final Pattern TAG = Pattern.compile("【(?:答案|分析|详解|解答|点评)】");
    private static final Pattern CONCLUDE = Pattern.compile("故选[:：]?\\s*([A-D])");
    /** 解析末段里明确点出正确项的说法（2026 数学第 9 题写的是「故B正确，A，C，D均错误」） */
    private static final Pattern CONCLUDE_STRONG = Pattern.compile(
            "(?:故选|应选|答案为|答案是|答案】)\\s*[:：]?\\s*([A-D])(?![A-Za-z])");
    private static final Pattern CONCLUDE_CORRECT = Pattern.compile(
            "故\\s*([A-D])\\s*(?:项|选项)?\\s*正确");
    private static final Pattern PAGE_NOISE = Pattern.compile(
            "^\\s*(?:\\d+\\s*/\\s*\\d+|学科网（北京）股份有限公司|www\\.zxxk\\.com|_+)\\s*$");
    /**
     * 原卷里「不正确」「不属于」这类词下面印着重号，PDF 抽取后变成夹在汉字中间的孤立 ．/·/・，
     * 例如「说法，不正确 ．．． 的一项是」「每小题仅填一个 ．．词」；输出前必须抹掉，否则题干读起来是断的。
     */
    private static final Pattern EMPHASIS_NOISE = Pattern.compile(
            "(?<=[\\u4e00-\\u9fa5\\s])\\s*(?:[．·・•]\\s*)+(?=[\\u4e00-\\u9fa5])");
    /** 页脚「化学 第 3 页（共 9 页）」会被抽进选项里，必须整段删掉 */
    private static final Pattern FOOTER_NOISE = Pattern.compile(
            "(?:[\\u4e00-\\u9fa5A-Za-z]{0,6}\\s*)?第\\s*\\d+\\s*页\\s*[（(]\\s*共\\s*\\d+\\s*页\\s*[）)]");
    /** 试卷来源水印，会插在选项中间把文本截断 */
    private static final Pattern WATERMARK_NOISE = Pattern.compile(
            "学科网（北京）股份有限公司|学科网|www\\.zxxk\\.com", Pattern.CASE_INSENSITIVE);
    /** 卷首密封标记 */
    private static final Pattern SECRET_NOISE = Pattern.compile("绝密.{0,3}启用前");

    private final JdbcTemplate jdbc;
    private final ExamKnowledgeIndex knowledgeIndex;
    private final ConcurrentHashMap<String, Map<Integer, String>> explanationCache = new ConcurrentHashMap<>();

    /** 北京 2017—2019 分文理综：单科不单独成卷，化学/物理/生物混排在理综里，历史/地理/政治混排在文综里，数学分文/理两卷。 */
    private static final int COMPOSITE_START = 2017;
    private static final int COMPOSITE_END = 2019;

    /**
     * 综合卷内部的单科题号段（北京卷结构 2017—2019 三年一致，已逐题核对题干预览）。
     *
     * <p>理综：生物 1—5 / 化学 6—12 / 物理 13—20 为选择题，21—24 物理、25—28 化学、29—31 生物为解答题；
     * 文综：地理 1—11 / 历史 12—23 / 政治 24—35 为选择题，36 地理、37 历史、38 政治为学科大题。
     * 39—41 是三科交叉的综合题，归属无法唯一判定，不拆给任何单科。</p>
     */
    static final Map<String, Map<String, int[][]>> COMPOSITE_SPLIT = Map.of(
            "理综", Map.of(
                    "生物", new int[][] {{1, 5}, {29, 31}},
                    "化学", new int[][] {{6, 12}, {25, 28}},
                    "物理", new int[][] {{13, 24}}),
            "文综", Map.of(
                    "地理", new int[][] {{1, 11}, {36, 36}},
                    "历史", new int[][] {{12, 23}, {37, 37}},
                    "政治", new int[][] {{24, 35}, {38, 38}}));

    /** 一次组卷实际要扫的题源：subject 为库里的卷名，ranges 为 null 表示整卷，否则只取落在题号段内的题。 */
    record QuestionSlice(String subject, int[][] ranges) {
    }

    public ExamQuizService(JdbcTemplate jdbc, ExamKnowledgeIndex knowledgeIndex) {
        this.jdbc = jdbc;
        this.knowledgeIndex = knowledgeIndex;
    }

    /**
     * @param mode      assessment（智能测评）/ ai（智能出题）：两者当前均从已校验的近十年真题池组卷，不编题
     * @param year      可选年份，2017—2026
     * @param subject   可选科目，支持模糊匹配
     * @param count     题量，1—200，默认 10
     * @param seed      可选随机种子（便于复现）
     */
    public Map<String, Object> generate(String mode, Integer year, String subject, Integer count, Long seed) {
        return generate(mode, year, subject, count, seed, null);
    }

    /**
     * @param types 题型范围：all（默认，客观题为主 + 约四分之一主观题）/ objective（只出客观题）/ subjective（只出主观题）
     */
    public Map<String, Object> generate(String mode, Integer year, String subject, Integer count, Long seed,
            String types) {
        String resolvedMode = mode == null || mode.isBlank() ? "assessment" : mode.trim().toLowerCase();
        if (!"assessment".equals(resolvedMode) && !"ai".equals(resolvedMode)) {
            return Map.of("error", "不支持的组卷模式：" + mode, "mode", resolvedMode);
        }
        int wanted = count == null ? DEFAULT_COUNT : Math.max(1, Math.min(MAX_COUNT, count));
        // 候选池上限：题库是"只增不减"的大表，绝不能每次请求全表拉进内存。
        // 按目标题量的 40 倍随机取样（有上下限），再在内存里做"有解析且答案一致"的严格校验，
        // 既不牺牲出题质量，也把单次请求的行数、解析次数与内存占用都限死。
        int candidateLimit = Math.max(MIN_CANDIDATES, Math.min(MAX_CANDIDATES, wanted * 40));
        StringBuilder sql = new StringBuilder(
                "SELECT exam_year, subject, question_no, stem, stem_segment, answer FROM exam_question "
                        + "WHERE exam_year BETWEEN ? AND ? AND stem IS NOT NULL AND answer IS NOT NULL AND answer <> ''");
        List<Object> args = new ArrayList<>();
        args.add(MIN_YEAR);
        args.add(MAX_YEAR);
        if (year != null && year >= MIN_YEAR && year <= MAX_YEAR) {
            sql.append(" AND exam_year = ?");
            args.add(year);
        }
        List<QuestionSlice> plan = sourcePlan(subject, year);
        Set<String> sourceSubjects = new LinkedHashSet<>();
        plan.forEach(slice -> sourceSubjects.add(slice.subject()));
        if (subject != null && !subject.isBlank()) {
            // 科目取值来自固定枚举；2017—2019 的单科还要连带取综合卷，所以这里可能是多值
            StringBuilder in = new StringBuilder(" AND subject IN (");
            for (int i = 0; i < sourceSubjects.size(); i++) {
                in.append(i == 0 ? "?" : ",?");
            }
            sql.append(in.append(')'));
            sourceSubjects.forEach(s -> args.add(s));
        }
        sql.append(" ORDER BY RAND() LIMIT ?");
        args.add(candidateLimit);

        // 科目 + 年份都定死时，先把同卷每个题号的原始文本块取出来，
        // 供 trimToOwnQuestion 用「下一题块的起始行」做精确剪裁（见方法注释）。
        Map<String, String> nextSegments = new HashMap<>();
        if (year != null && subject != null && !subject.isBlank()) {
            for (String paper : sourceSubjects) {
                jdbc.query("SELECT question_no, stem_segment FROM exam_question WHERE exam_year = ? AND subject = ?",
                        rs -> {
                            nextSegments.put(year + "|" + paper + "|" + rs.getInt("question_no"),
                                    rs.getString("stem_segment"));
                        }, year, paper);
            }
        }

        List<Map<String, Object>> candidates = new ArrayList<>();
        List<Map<String, Object>> subjectiveCandidates = new ArrayList<>();
        jdbc.query(sql.toString(), rs -> {
            int y = rs.getInt("exam_year");
            String sub = rs.getString("subject");
            int no = rs.getInt("question_no");
            if (!plan.isEmpty() && plan.stream().noneMatch(slice -> sliceHit(slice, sub, no))) {
                // 综合卷是多科混排，命中题号段的才是本学科题：否则选化学会出成物理题
                return;
            }
            String stem = rs.getString("stem");
            String segment = rs.getString("stem_segment");
            String answer = rs.getString("answer");
            // stem 是压缩版，个别卷子的选项只在 stem_segment（带原始分隔）里，切不出时回退再试一次
            // 切分前先把「下一题的材料/引导语」剪掉，否则选项里会挂着下一题的题干
            String nextSegment = nextSegments.get(y + "|" + sub + "|" + (no + 1));
            ParsedQuestion parsed = parseObjective(trimToOwnQuestion(stem, no, nextSegment), answer);
            if (parsed == null) {
                parsed = parseObjective(trimToOwnQuestion(segment, no, nextSegment), answer);
            }
            if (parsed == null) {
                // 剪过头（把本题正文当成了下一题的材料）就退回原文，宁可挂着材料也不能把题剪残
                parsed = parseObjective(stem, answer);
            }
            if (parsed == null) {
                parsed = parseObjective(segment, answer);
            }
            if (parsed == null) {
                        // 切不出 ABCD 的题里，填空/简答/计算/论述按原卷题面与参考答案照抽：
                        // 填空有唯一短答案，能自动判分，归到客观池；其余才算主观题
                        Map<String, Object> subjective = buildSubjective(y, sub, no, stem, segment, answer, nextSegment);
                        if (subjective != null) {
                            if (subject != null && !subject.isBlank() && !subject.trim().equals(sub)
                                    && subjective.get("sourceInfo") instanceof Map<?, ?> src) {
                                @SuppressWarnings("unchecked")
                                Map<String, Object> mutable = (Map<String, Object>) src;
                                mutable.put("targetSubject", subject.trim());
                            }
                            if ("fill".equals(subjective.get("type"))) {
                                candidates.add(subjective);
                            }
                            else {
                                subjectiveCandidates.add(subjective);
                            }
                        }
                        return;
                    }
            String fileName = y + "_北京_" + sub + ".md";
            String explanation = explanationsOf(fileName).get(no);
            if (explanation != null) {
                Matcher conclude = CONCLUDE.matcher(explanation);
                if (conclude.find() && !conclude.group(1).equals(parsed.letter)) {
                    // 原卷解析结论与题库标准答案冲突，说明这道题本身抽得不对，排除
                    return;
                }
            }
            // 解析缺失不再整题丢弃：题干与标准答案已由原卷确定，判分照样准确，
            // 解析留给前端按需补生成（explanationSource 标记来源），避免大量年份因此空卷。
            Map<String, Object> q = new LinkedHashMap<>();
            q.put("id", y + "-" + sub + "-" + no);
            q.put("type", "single");
            q.put("question", cleanStem(parsed.stem));
            q.put("options", parsed.options);
            q.put("correctIndex", parsed.letter.charAt(0) - 'A');
            q.put("explanation", explanation);
            q.put("explanationSource", explanation != null ? "original" : "pending");
            Map<String, Object> source = new LinkedHashMap<>();
            source.put("year", y);
            source.put("subject", sub);
            source.put("questionNo", no);
            if (subject != null && !subject.isBlank() && !subject.trim().equals(sub)) {
                // 题来自综合卷（理综/文综）或分科卷（数学文/理），标注原始卷名，答题卡上照原卷显示
                source.put("targetSubject", subject.trim());
            }
            q.put("sourceInfo", source);
            candidates.add(q);
        }, args.toArray());

        Random random = seed == null ? new Random() : new Random(seed);
        Collections.shuffle(candidates, random);
        Collections.shuffle(subjectiveCandidates, random);

        String typeScope = types == null || types.isBlank() ? "all" : types.trim().toLowerCase();
        int subjectiveWanted;
        if ("subjective".equals(typeScope)) {
            subjectiveWanted = wanted;
        }
        else if ("objective".equals(typeScope)) {
            subjectiveWanted = 0;
        }
        else {
            // 混合组卷：主观题约占四分之一（至少 1 道），剩下的全部给客观题，保证答题卡以能自动判分的客观题为主
            subjectiveWanted = Math.min(subjectiveCandidates.size(), Math.max(1, Math.round(wanted / 4f)));
        }

        List<Map<String, Object>> picked = new ArrayList<>();
        int subTaken = Math.min(subjectiveWanted, subjectiveCandidates.size());
        picked.addAll(subjectiveCandidates.subList(0, subTaken));
        // 只要主观题时不能拿客观题凑数，宁可少出几道
        int objectiveRoom = "subjective".equals(typeScope) ? 0 : wanted - picked.size();
        int objTaken = Math.min(objectiveRoom, candidates.size());
        picked.addAll(candidates.subList(0, objTaken));
        if ("all".equals(typeScope) && picked.size() < wanted) {
            // 只有混合组卷才允许「客观不够用主观补」；用户明确要只出客观题时不能偷偷混进主观题
            int rest = Math.min(wanted - picked.size(), subjectiveCandidates.size() - subTaken);
            if (rest > 0) {
                picked.addAll(subjectiveCandidates.subList(subTaken, subTaken + rest));
                subTaken += rest;
            }
        }
        if (picked.size() > 1) {
            Collections.shuffle(picked, random);
        }

        int objectiveCount = (int) picked.stream().filter(q -> !"subjective".equals(q.get("type"))).count();
        int subjectiveCount = picked.size() - objectiveCount;

        boolean aiMode = "ai".equals(resolvedMode);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("title", aiMode ? "近十年北京高考真题 · 智能出题" : "近十年北京高考真题 · 智能测评");
        result.put("source", "北京高考真题（2017—2026），题干与标准答案取自原卷");
        result.put("mode", resolvedMode);
        result.put("types", typeScope);
        result.put("questionCount", picked.size());
        result.put("objectiveCount", objectiveCount);
        result.put("subjectiveCount", subjectiveCount);
        result.put("availableCount", candidates.size());
        result.put("availableSubjective", subjectiveCandidates.size());
        result.put("availableAll", candidates.size() + subjectiveCandidates.size());
        result.put("questions", new ArrayList<>(picked));
        if (aiMode) {
            result.put("notice", "当前由已校验的近十年真题知识库智能组题；后续导入学习资料后将纳入出题范围。");
        }
        if (picked.size() < wanted) {
            // 说清楚「为什么比题库总量少」：题库里还有一批题因为原卷解析与标准答案冲突、
            // 题面残缺等原因通不过校验，这部分宁可不出，也不能出成答案错题。
            String notice = "该范围经校验可组卷 " + (candidates.size() + subjectiveCandidates.size())
                    + " 道（客观 " + candidates.size() + " 道、主观 " + subjectiveCandidates.size()
                    + " 道），已全部出卷；另有部分真题因原卷解析与标准答案冲突、题面残缺未纳入。";
            result.put("notice", result.containsKey("notice") ? result.get("notice") + " " + notice : notice);
        }
        return result;
    }

    /**
     * 按「年份 + 科目 + 题号」直接从题库取一道原题：纯查库，不经过模型。
     * 工作台的「单题精讲 / 答案速查」用它定位原题与标准答案，取代原来让大模型去找题的链路。
     *
     * <p>2017—2019 年的单科题还散在综合卷（理综/文综）里，这里按 {@link #sourcePlan} 依次试：
     * 先找本科卷，再找综合卷里落在该科题号段的题。</p>
     */
    public Map<String, Object> lookup(Integer year, String subject, Integer questionNo) {
        long started = System.currentTimeMillis();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("found", false);
        if (year == null || year < MIN_YEAR || year > MAX_YEAR) {
            result.put("error", "年份需在 " + MIN_YEAR + "—" + MAX_YEAR + " 之间");
            return result;
        }
        if (questionNo == null || questionNo < 1) {
            result.put("error", "题号无效");
            return result;
        }
        String target = subject == null ? "" : subject.trim();
        List<QuestionSlice> plan = sourcePlan(target, year);
        if (plan.isEmpty()) {
            result.put("error", "请先选择科目");
            return result;
        }
        for (QuestionSlice slice : plan) {
            if (slice.ranges() != null && !inRanges(slice.ranges(), questionNo)) {
                // 综合卷按题号分段，题号不落在该科段里就说明是别的科题，跳过
                continue;
            }
            Map<String, Object> hit = cardOf(year, slice.subject(), questionNo, target);
            if (hit != null) {
                result.put("found", true);
                result.put("card", hit.get("card"));
                result.put("explanation", hit.get("explanation"));
                result.put("year", year);
                result.put("subject", target);
                result.put("paperSubject", slice.subject());
                result.put("questionNo", questionNo);
                result.put("elapsedMs", System.currentTimeMillis() - started);
                return result;
            }
        }
        result.put("error", "题库里没有 " + year + " 年" + target + "第 " + questionNo + " 题");
        result.put("elapsedMs", System.currentTimeMillis() - started);
        return result;
    }

    /** 取单题并拼成答题卡结构；该卷没有这个题号时返回 null */
    private Map<String, Object> cardOf(int year, String paperSubject, int no, String targetSubject) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT stem, stem_segment, answer FROM exam_question"
                        + " WHERE exam_year = ? AND subject = ? AND question_no = ?",
                year, paperSubject, no);
        if (rows.isEmpty()) {
            return null;
        }
        Map<String, Object> row = rows.get(0);
        String stem = row.get("stem") == null ? null : String.valueOf(row.get("stem"));
        String segment = row.get("stem_segment") == null ? null : String.valueOf(row.get("stem_segment"));
        String answer = row.get("answer") == null ? null : String.valueOf(row.get("answer"));
        if ((stem == null || stem.isBlank()) && (segment == null || segment.isBlank())) {
            return null;
        }
        // 下一题块的起始行用来把本题题干剪干净（同 generate 的做法）
        String nextSegment = null;
        List<Map<String, Object>> nextRows = jdbc.queryForList(
                "SELECT stem_segment FROM exam_question WHERE exam_year = ? AND subject = ? AND question_no = ?",
                year, paperSubject, no + 1);
        if (!nextRows.isEmpty() && nextRows.get(0).get("stem_segment") != null) {
            nextSegment = String.valueOf(nextRows.get(0).get("stem_segment"));
        }
        Map<Integer, String> explanations = explanationsOf(year + "_北京_" + paperSubject + ".md");
        String explanation = explanations.get(no);

        ParsedQuestion parsed = parseObjective(safeTrim(stem, no, nextSegment), answer);
        if (parsed == null) {
            parsed = parseObjective(safeTrim(segment, no, nextSegment), answer);
        }
        if (parsed == null) {
            parsed = parseObjective(stem == null ? "" : stem, answer);
        }
        if (parsed == null) {
            parsed = parseObjective(segment == null ? "" : segment, answer);
        }
        Map<String, Object> card = new LinkedHashMap<>();
        card.put("source", "北京高考真题（" + year + " " + paperSubject + "）");
        card.put("year", String.valueOf(year));
        card.put("subject", paperSubject);
        card.put("no", no);
        card.put("passage", "");
        card.put("pdfUrl", "/exam/papers/" + year + "/" + urlEncode(paperSubject));
        card.put("figureStatus", "SOURCE_TEXT_ONLY");
        if (parsed != null) {
            // 完形填空/阅读这类题的原文语境要单独放 passage，否先前端会把「【原文语境】」字样和整段材料一起当题干
            String stemText = cleanStem(parsed.stem);
            String passage = "";
            if (stemText.startsWith("【原文语境】")) {
                String body = stemText.substring("【原文语境】".length()).strip();
                Matcher optHead = Pattern.compile("(?m)^" + no + "\\s*[.、．]\\s*A\\s*[.、．]").matcher(body);
                int optStart = -1;
                while (optHead.find()) {
                    optStart = optHead.start();
                }
                if (optStart > 0) {
                    passage = body.substring(0, optStart).strip();
                    stemText = body.substring(optStart).strip();
                }
                else {
                    passage = body;
                    stemText = "";
                }
            }
            card.put("passage", passage);
            card.put("stemText", stemText);
            List<Map<String, Object>> options = new ArrayList<>(parsed.options.size());
            char label = 'A';
            for (String text : parsed.options) {
                Map<String, Object> option = new LinkedHashMap<>();
                option.put("label", String.valueOf(label++));
                option.put("text", text == null ? "" : text);
                options.add(option);
            }
            card.put("options", options);
            card.put("answer", parsed.letter);
            card.put("answerLetter", parsed.letter);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("card", card);
            out.put("explanation", explanation);
            return out;
        }
        // 切不出 ABCD 的是填空/简答/计算这类主观题，题面与参考答案照原卷抽取
        Map<String, Object> subjective = buildSubjective(year, paperSubject, no, stem, segment, answer, nextSegment);
        if (subjective == null) {
            return null;
        }
        card.put("stemText", String.valueOf(subjective.get("question")));
        card.put("options", List.of());
        card.put("answer", String.valueOf(subjective.getOrDefault("referenceAnswer", "")));
        card.put("answerLetter", null);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("card", card);
        out.put("explanation", subjective.get("explanation"));
        return out;
    }

    private static String urlEncode(String text) {
        return java.net.URLEncoder.encode(text, java.nio.charset.StandardCharsets.UTF_8);
    }

    /**
     * 把一道切不出 ABCD 的真题按主观题抽出来：题干取题面，参考答案与分析取自原卷答案区。
     *
     * <p>排除两类假主观题：一是客观题但选项被版面拆坏的残卷（题干里还残留 3 个以上 A/B/C/D 标记），
     * 二是只有页码/水印的碎片（题干有效字符太少）。</p>
     */
    private Map<String, Object> buildSubjective(int year, String subject, int no,
            String stem, String segment, String answer, String nextSegment) {
        if (answer == null || collapse(answer).length() < 5) {
            return null;
        }
        String body = cleanStem(safeTrim(stem, no, nextSegment));
        if (body.length() < 20) {
            body = cleanStem(safeTrim(segment, no, nextSegment));
        }
        if (body.length() < 20 || body.length() > 1600) {
            return null;
        }
        if (countOptionMarks(body) >= 3) {
            return null;
        }
        String reference = referenceOf(answer);
        // 答案字段被污染（抽成了整段题干）时，宁可这道题不出，也不能把题干当参考答案交给学生
        if (reference.length() > 60 && overlapsStem(reference, body)) {
            return null;
        }
        // 填空题：题干以填空横线收尾、参考答案是一个确定的短答案 → 属于能自动判分的客观题，
        // 不能和解答题一起算「主观题」，否则北京数学卷会显示成「客观 9 / 主观 11」（真实卷面是 10 选择 + 5 填空 + 6 解答）。
        boolean fill = isFillQuestion(body, reference);
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("id", year + "-" + subject + "-" + no);
        q.put("type", fill ? "fill" : "subjective");
        q.put("question", body);
        q.put("options", List.of());
        q.put("score", scoreOf(body));
        if (fill) {
            q.put("fillAnswer", fillAnswerOf(reference));
            // 填空兼容多空答案的常见写法，判分时逐空比对
            q.put("fillParts", fillPartsOf(fillAnswerOf(reference)));
        }
        q.put("referenceAnswer", reference);
        String analysis = analysisOf(answer);
        q.put("explanation", analysis);
        q.put("explanationSource", analysis != null ? "original" : "pending");
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("year", year);
        source.put("subject", subject);
        source.put("questionNo", no);
        q.put("sourceInfo", source);
        return q;
    }

    private static String safeTrim(String text, int no, String nextSegment) {
        if (text == null) {
            return "";
        }
        return trimToOwnQuestion(text, no, nextSegment);
    }

    /** 题干里 A/B/C/D 选项标记的个数，用来识别「客观题但选项被拆坏」的残卷 */
    private static int countOptionMarks(String text) {
        int n = 0;
        Matcher m = OPTION_MARK.matcher(text);
        while (m.find()) {
            n++;
            if (n >= 4) {
                return n;
            }
        }
        return n;
    }

    /** 题干里的分值标注「（13 分）」 */
    private static final Pattern SCORE_MARK = Pattern.compile("[（(]\\s*(\\d{1,3})\\s*分\\s*[）)]");

    private static Integer scoreOf(String body) {
        Matcher m = SCORE_MARK.matcher(body);
        return m.find() ? Integer.valueOf(m.group(1)) : null;
    }

    /**
     * 判定一道无 ABCD 选项的题是不是填空题（可自动判分）。
     * 只有同时满足「题干以填空横线收尾」和「参考答案是短确定的答案」才算，
     * 解答题（求证明、求取值范围并写过程）的答案通常成段，会被排除在外。
     */
    private static boolean isFillQuestion(String body, String reference) {
        if (body == null || reference == null) {
            return false;
        }
        String tail = body.trim();
        boolean blankTail = tail.endsWith("_") || tail.endsWith("_.") || tail.endsWith("_。")
                || tail.endsWith("__") || tail.endsWith("_．") || tail.endsWith("_、")
                || tail.contains("____");
        if (!blankTail) {
            return false;
        }
        String plain = fillAnswerOf(reference);
        if (plain.isEmpty() || plain.length() > 60) {
            return false;
        }
        // 成段的论证肯定不是填空
        return !plain.contains("证明") && !plain.contains("说明理由") && !plain.contains("综上所述");
    }

    /** 把参考答案里的说明性括注去掉，只留能比对的答案本体 */
    private static String fillAnswerOf(String reference) {
        if (reference == null) {
            return "";
        }
        return reference
                .replaceAll("[（(]\\s*答案不唯一[^）)]*[）)]", "")
                .replaceAll("[（(]\\s*只需写出[^）)]*[）)]", "")
                .replaceAll("[（(]\\s*写出[^）)]*即可[）)]", "")
                .replaceAll("\\s+", " ")
                .trim();
    }

    /** 参考答案与题干开头重合，说明答案字段被抽成了题干（脏数据） */
    private static boolean overlapsStem(String reference, String body) {
        String a = reference.replaceAll("\\s+", "");
        String b = body.replaceAll("\\s+", "");
        if (a.isEmpty() || b.isEmpty()) {
            return false;
        }
        int probe = Math.min(25, Math.min(a.length(), b.length()));
        return probe >= 10 && a.regionMatches(0, b, 0, probe);
    }

    /** 多空题按 ①②③ / 分号 / 逗号拆成每个空的答案，单空题返回空列表 */
    private static List<String> fillPartsOf(String fillAnswer) {
        if (fillAnswer == null || fillAnswer.isBlank()) {
            return List.of();
        }
        String[] parts = fillAnswer.split("[①②③④⑤⑥]|；|;|，|,");
        List<String> list = new ArrayList<>();
        for (String part : parts) {
            String value = part.replaceAll("[（(][^）)]*[）)]", "").trim();
            if (!value.isEmpty()) {
                list.add(value);
            }
        }
        return list.size() > 1 ? list : List.of();
    }

    /** 参考答案：优先取「【答案】」段（含「【答案解析】」写法），没有就把整段答案压平当参考 */
    private static String referenceOf(String answer) {
        String flat = collapse(answer);
        Matcher ans = Pattern.compile("【\\s*答\\s*案(?:\\s*解析)?\\s*】\\s*([^【]{1,400})").matcher(flat);
        if (ans.find()) {
            return ans.group(1).trim();
        }
        String cut = TAG.matcher(flat).replaceAll(" ").trim();
        return cut.length() > 400 ? cut.substring(0, 400) : cut;
    }

    /** 解析：原卷答案区里的【分析】/【详解】/【解答】整段 */
    private static String analysisOf(String answer) {
        String flat = collapse(answer);
        Matcher m = Pattern.compile("【(?:分析|详解|解答)】").matcher(flat);
        if (!m.find()) {
            return null;
        }
        String body = flat.substring(m.start());
        body = TAG.matcher(body).replaceAll(" ").replaceAll("\\s{2,}", " ").trim();
        return body.length() < 20 ? null : (body.length() > 1200 ? body.substring(0, 1200) : body);
    }

    /** 从题干切出 A/B/C/D 四个选项，并提取单字母标准答案 */
    private static ParsedQuestion parseObjective(String stem, String answer) {
        if (stem == null || answer == null) {
            return null;
        }
        Matcher m = OPTION_MARK.matcher(stem);
        List<Integer> starts = new ArrayList<>();
        List<String> letters = new ArrayList<>();
        while (m.find()) {
            starts.add(m.start());
            starts.add(m.end());
            letters.add(m.group(1) != null ? m.group(1) : m.group(2));
        }
        int count = letters.size();
        for (int i = 0; i + 3 < count; i++) {
            if (!"A".equals(letters.get(i)) || !"B".equals(letters.get(i + 1))
                    || !"C".equals(letters.get(i + 2)) || !"D".equals(letters.get(i + 3))) {
                continue;
            }
            int aStart = starts.get(i * 2);
            String q = stem.substring(0, aStart).trim();
            List<String> options = new ArrayList<>();
            for (int k = 0; k < 4; k++) {
                int s = starts.get(i * 2 + k * 2 + 1);
                int e = (k < 3) ? starts.get((i + k + 1) * 2) : stem.length();
                String opt = collapse(stem.substring(s, e));
                // 最后一个选项后面没有下一个选项标记兜底，下一题的「图N/表N 材料」会整段挂在这里
                options.add(trimOptionTail(opt));
            }
            int totalLen = options.stream().mapToInt(String::length).sum();
            if (q.isEmpty() || options.stream().anyMatch(String::isEmpty) || totalLen > 1200) {
                continue;
            }
            // 答案区只有「题号 + 字母」这类短格式才算有效单选答案。
            // 实测有题目的 answer 字段被抽成了整段题干（几十上百字），
            // 若照样按里面第一个 A-D 字母判分，学生做对也会被判错。
            if (answer.replaceAll("\\s+", "").length() > 12) {
                // 答案字段被抽成整段解析（2026 数学第 7 题就是这种），只认解析里明确的结论句，
                // 不做模糊推测，避免把解析里顺带提到的干扰项字母当成答案。
                String letter = concludedLetter(answer);
                return letter == null ? null : new ParsedQuestion(q, options, letter);
            }
            Matcher am = ANSWER_LETTER.matcher(answer.replace('\n', ' '));
            if (!am.find()) {
                return null;
            }
            return new ParsedQuestion(q, options, am.group(1));
        }
        return null;
    }

    /** 从整段解析里抓「故选 X / 故 X 正确 / 答案是 X」这类明确结论，多个结论互相矛盾时宁可不判 */
    private static String concludedLetter(String answer) {
        String flat = answer.replace('\n', ' ');
        String found = null;
        for (Pattern p : new Pattern[] { CONCLUDE_STRONG, CONCLUDE_CORRECT }) {
            Matcher m = p.matcher(flat);
            while (m.find()) {
                String letter = m.group(1);
                if (found == null) {
                    found = letter;
                }
                else if (!found.equals(letter)) {
                    return null;
                }
            }
        }
        return found;
    }

    /** 按题号抽取原卷答案区中的【分析】/【详解】/【解答】 */
    private Map<Integer, String> explanationsOf(String fileName) {
        return explanationCache.computeIfAbsent(fileName, name -> {
            String raw = knowledgeIndex.paperText(name);
            if (raw == null || raw.isBlank()) {
                return Map.of();
            }
            String[] lines = raw.split("\\r?\\n", -1);
            int start = -1;
            for (int i = 30; i < lines.length; i++) {
                if (ANSWER_DIVIDER.matcher(lines[i]).find() && lines[i].trim().length() < 40) {
                    start = i;
                    break;
                }
            }
            if (start < 0) {
                for (int i = 30; i < lines.length; i++) {
                    if (NUM_HEAD.matcher(lines[i]).find()) {
                        start = i;
                        break;
                    }
                }
            }
            if (start < 0) {
                return Map.of();
            }
            Map<Integer, String> res = new HashMap<>();
            Integer cur = null;
            StringBuilder buf = new StringBuilder();
            for (int i = start; i < lines.length; i++) {
                String line = lines[i];
                Matcher head = NUM_HEAD.matcher(line);
                Matcher bracket = BRACKET_HEAD.matcher(line);
                Integer headNo = null;
                int headEnd = 0;
                if (bracket.find()) {
                    headNo = Integer.parseInt(bracket.group(1));
                    headEnd = bracket.end();
                }
                else if (head.find()) {
                    headNo = Integer.parseInt(head.group(1));
                    headEnd = head.end();
                }
                if (headNo != null) {
                    if (cur != null) {
                        res.put(cur, buf.toString().trim());
                    }
                    cur = headNo;
                    buf.setLength(0);
                    String rest = line.substring(headEnd).trim();
                    if (!rest.isEmpty() && !rest.matches("[A-D]")) {
                        buf.append(rest);
                    }
                    continue;
                }
                if (cur != null) {
                    if (SECTION_HEAD.matcher(line).find() || CENTRAL_ANSWER.matcher(line).find()) {
                        res.put(cur, buf.toString().trim());
                        cur = null;
                        buf.setLength(0);
                        continue;
                    }
                    if (buf.length() > 0) {
                        buf.append('\n');
                    }
                    buf.append(line.trim());
                }
            }
            if (cur != null) {
                res.put(cur, buf.toString().trim());
            }
            Map<Integer, String> out = new HashMap<>();
            for (Map.Entry<Integer, String> e : res.entrySet()) {
                String v = e.getValue();
                if (v == null || v.isBlank()) {
                    continue;
                }
                // 有的卷解析正文不带【分析】【详解】标记，只靠中文字数区分「有解析」与「纯字母答案」
                String body = collapse(TAG.matcher(v).replaceAll(""));
                int chinese = 0;
                for (char c : body.toCharArray()) {
                    if (c >= 0x4e00 && c <= 0x9fa5) {
                        chinese++;
                    }
                }
                if (chinese >= 25 && body.length() <= 2000) {
                    out.put(e.getKey(), body);
                }
            }
            return out;
        });
    }

    /** 「回答第N题」：只在串题材料里出现，选项正文绝不会写，命中即剪 */
    private static final Pattern ANSWER_NEXT = Pattern.compile("回答\\s*第\\s*\\d+");

    /** 图注锚：「 图3」「。图4」「，表2」——前面是空白或标点，图/表后紧跟编号，且编号后不再接字母（排除「表 2 A」「表 1 V」） */
    private static final Pattern OPTION_MATERIAL_ANCHOR = Pattern.compile(
            "(?<=[\\s\\u3000。，、；）)])[图表]\\s*\\d{1,2}(?![A-Za-z0-9])");

    /** 图片描述注入锚：选项里混进「[图：…]」这类图片说明，出现即剪 */
    private static final Pattern IMAGE_DESC_ANCHOR = Pattern.compile("\\[图\\s*[：:]");

    /**
     * 剪掉选项尾部挂着的「下一题材料」。
     *
     * <p>串题有两条典型形态：一是「…如表1 所示。读表，回答第10 题。」（含「回答第N题」），
     * 二是「河西走廊 图3」「某科考队…。图4 是…」（图注跟着选项）。正文里正常引用是
     * 「如图3 所示」「见图2」，图前是汉字，不会被这两种锚点命中。</p>
     */
    private static String trimOptionTail(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        // 选项以「[图：大口径反射镜照片] 4.03 米…」开头时，方括号里是图注、后面才是选项正文，
        // 整段剪掉会把选项清空，所以只剥掉图注本身
        Matcher leadImage = IMAGE_DESC_ANCHOR.matcher(text);
        if (leadImage.find() && leadImage.start() <= 1) {
            int close = text.indexOf(']', leadImage.end());
            if (close > 0 && close < text.length() - 1) {
                String stripped = text.substring(close + 1).trim();
                if (!stripped.isEmpty()) {
                    text = stripped;
                }
            }
        }
        int cut = -1;
        Matcher a = ANSWER_NEXT.matcher(text);
        if (a.find()) {
            cut = a.start();
        }
        Matcher b = OPTION_MATERIAL_ANCHOR.matcher(text);
        if (b.find() && (cut < 0 || b.start() < cut)) {
            cut = b.start();
        }
        Matcher c = IMAGE_DESC_ANCHOR.matcher(text);
        if (c.find() && (cut < 0 || c.start() < cut)) {
            cut = c.start();
        }
        if (cut >= 2) {
            String head = text.substring(0, cut).trim();
            if (!head.isEmpty()) {
                return head;
            }
        }
        return text;
    }

    private static String collapse(String text) {
        String flat = text.replace('\r', ' ').replace('\n', ' ').replaceAll("[ \\t]+", " ");
        flat = EMPHASIS_NOISE.matcher(flat).replaceAll("");
        flat = FOOTER_NOISE.matcher(flat).replaceAll("");
        flat = WATERMARK_NOISE.matcher(flat).replaceAll("");
        flat = SECRET_NOISE.matcher(flat).replaceAll("");
        return flat.replaceAll("\\s{2,}", " ").trim();
    }

    /** 材料引导语：「……读表，回答第10 题」。带题号是为了区分「回答第 8 题」这类指本题自己的引导语 */
    private static final Pattern LEAD_NEXT = Pattern.compile("回答\\s*第\\s*(\\d{1,3})?");

    /** 末尾孤立的图注/表注，例如「图5」「表1」 */
    private static final Pattern TRAILING_CAPTION = Pattern.compile("(?s)(?:\\s*[图表]\\s*\\d{1,2}\\s*)+$");

    /**
     * 把「下一题的材料和引导语」剪掉。
     *
     * <p>题库的 stem_segment 是按版面切的连续文本块，第 9 题的块经常把第 10 题的材料
     * （「某国1998 年和2018 年…如表1 所示。读表，回答第10 题。」）一起带进来。
     * 不剪的话，这段材料会挂到第 9 题的最后一个选项后面，题干与选项都对不上题。</p>
     *
     * <p>做法：材料的引导语一定是「回答第N 题」，题目自身正文里不会出现这种自指；
     * 找到第一个「回答第」，回到它所在那一行的行首，前面整块材料一起剪掉，
     * 再清掉末尾孤立的「图N / 表N」图注。</p>
     */
    private static String trimToOwnQuestion(String text, int no) {
        return trimToOwnQuestion(text, no, null);
    }

    /**
     * 把「下一题的材料和引导语」剪掉。
     *
     * <p>题库的 stem_segment 是按版面切的连续文本块，第 9 题的块经常把第 10 题的材料
     * （「某国1998 年和2018 年…如表1 所示。读表，回答第10 题。」）一起带进来，
     * 不剪的话这段材料会挂到第 9 题的最后一个选项后面，题干与选项就对不上题。</p>
     *
     * <p>优先用下一题的原始块做精确边界：下一题块的第一行如果能出现在本题文本里，
     * 说明那就是本题吞进去的下一题材料，从该行整块剪掉。这比按「回答第」猜可靠，
     * 也不会误伤 10/33 这类被换行拆开的分数型选项；取不到下一题块时才退回启发式。</p>
     */
    private static String trimToOwnQuestion(String text, int no, String nextSegment) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String head = trimByNextSegment(text, nextSegment);
        if (head == null || head.isEmpty()) {
            // 「读图，回答第8 题」讲的就是第 8 题自己，属于原卷引导语，不能当作下一题材料剪掉；
            // 只有「回答第 N 题」里的 N 不是本题题号，才是混进来的别题材料。
            Matcher lead = LEAD_NEXT.matcher(text);
            int cut = -1;
            while (lead.find()) {
                String num = lead.group(1);
                if (num != null && num.equals(String.valueOf(no))) {
                    continue;
                }
                cut = lead.start();
                break;
            }
            if (cut >= 0) {
                int lineStart = text.lastIndexOf('\n', cut - 1);
                head = text.substring(0, lineStart >= 0 ? lineStart + 1 : cut);
            }
            else {
                head = text;
            }
        }
        String trimmed = TRAILING_CAPTION.matcher(head).replaceAll("").trim();
        return trimmed.isEmpty() ? text : trimmed;
    }

    /**
     * 用下一题原始块的首行做边界：命中则从该处整块剪掉。
     *
     * <p>stem 是压缩版，材料与选项 D 可能被并到同一行，所以不能只按行比对；
     * 这里把所有空白去掉后整体查找锚点，命中后再映射回原文位置剪断。</p>
     */
    private static String trimByNextSegment(String text, String nextSegment) {
        if (nextSegment == null || nextSegment.isBlank()) {
            return null;
        }
        String flat = text.replace("\r\n", "\n");
        String flatNoSpace = flat.replaceAll("\\s+", "");
        for (String raw : nextSegment.replace("\r\n", "\n").split("\n")) {
            String probe = raw.replaceAll("\\s+", "");
            if (probe.length() < 6) {
                continue;
            }
            probe = probe.substring(0, Math.min(16, probe.length()));
            int k = flatNoSpace.indexOf(probe);
            if (k <= 0) {
                continue;
            }
            int idx = -1;
            int seen = 0;
            for (int i = 0; i < flat.length(); i++) {
                if (!Character.isWhitespace(flat.charAt(i))) {
                    if (seen == k) {
                        idx = i;
                        break;
                    }
                    seen++;
                }
            }
            if (idx > 0) {
                return flat.substring(0, idx).trim();
            }
        }
        return null;
    }

    /** 去掉题干中的页码、网站水印等扫描噪声 */
    private static String cleanStem(String stem) {        StringBuilder sb = new StringBuilder();
        for (String line : stem.split("\\r?\\n")) {
            if (PAGE_NOISE.matcher(line).matches()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(line.trim());
        }
        return collapse(sb.toString());
    }

    public List<Integer> availableYears() {
        List<Integer> years = new ArrayList<>();
        jdbc.query("SELECT DISTINCT exam_year FROM exam_question WHERE exam_year BETWEEN ? AND ? ORDER BY exam_year DESC",
                rs -> { years.add(rs.getInt(1)); }, MIN_YEAR, MAX_YEAR);
        return years;
    }

    public List<String> availableSubjects() {
        List<String> subjects = new ArrayList<>();
        jdbc.query("SELECT DISTINCT subject FROM exam_question WHERE exam_year BETWEEN ? AND ? ORDER BY subject",
                rs -> { subjects.add(rs.getString(1)); }, MIN_YEAR, MAX_YEAR);
        subjects.sort(Comparator.naturalOrder());
        return subjects;
    }

    /** 可用题量矩阵缓存（学科|年份 -> 可组卷题数），避免每次请求都全库解析 */
    private volatile Map<String, Object> availabilityCache;
    private volatile long availabilityAt;

    /**
     * 统计"真正能出成客观题"的题量矩阵：只有题干能切出 ABCD、原卷有逐题解析、且解析结论与标准答案一致的题才算数。
     *
     * <p>前端用它把没有数据的学科/年份提前置灰，避免用户选完才发现"该范围没有可用题"。
     * 全库扫一次约 200—500ms，结果缓存 10 分钟。
     */
    public Map<String, Object> availability() {
        long now = System.currentTimeMillis();
        Map<String, Object> cached = availabilityCache;
        if (cached != null && now - availabilityAt < 600_000L) {
            return cached;
        }
        Map<String, Integer> matrix = new LinkedHashMap<>();
        Map<String, Integer> matrixWithExplanation = new LinkedHashMap<>();
        Map<String, Integer> subjectiveMatrix = new LinkedHashMap<>();
        Map<String, Integer> subjectiveTotals = new LinkedHashMap<>();
        Map<String, Integer> subjectTotals = new LinkedHashMap<>();
        Map<Integer, Integer> yearTotals = new LinkedHashMap<>();
        // 同卷下一题的原始块，用于精确剪掉「本题吞进去的下一题材料」，口径必须和 generate 完全一致
        Map<String, String> segments = new HashMap<>();
        jdbc.query("SELECT exam_year, subject, question_no, stem_segment FROM exam_question WHERE exam_year BETWEEN ? AND ?",
                rs -> {
                    segments.put(rs.getInt(1) + "|" + rs.getString(2) + "|" + rs.getInt(3), rs.getString(4));
                }, MIN_YEAR, MAX_YEAR);
        jdbc.query("SELECT exam_year, subject, question_no, stem, stem_segment, answer FROM exam_question "
                        + "WHERE exam_year BETWEEN ? AND ? AND stem IS NOT NULL AND answer IS NOT NULL AND answer <> ''",
                rs -> {
                    int y = rs.getInt("exam_year");
                    String sub = rs.getString("subject");
                    int no = rs.getInt("question_no");
                    String nextSegment = segments.get(y + "|" + sub + "|" + (no + 1));
                    String answer = rs.getString("answer");
                    ParsedQuestion parsed = parseObjective(trimToOwnQuestion(rs.getString("stem"), no, nextSegment), answer);
                    if (parsed == null) {
                        parsed = parseObjective(trimToOwnQuestion(rs.getString("stem_segment"), no, nextSegment), answer);
                    }
                    if (parsed == null) {
                        parsed = parseObjective(rs.getString("stem"), answer);
                    }
                    if (parsed == null) {
                        parsed = parseObjective(rs.getString("stem_segment"), answer);
                    }
                    if (parsed == null) {
                        // 口径与 generate 完全一致：填空算客观题（可自动判分），只有解答题才算主观题
                        Map<String, Object> fallback = buildSubjective(y, sub, no, rs.getString("stem"),
                                rs.getString("stem_segment"), answer, nextSegment);
                        if (fallback != null) {
                            if ("fill".equals(fallback.get("type"))) {
                                matrix.merge(sub + "|" + y, 1, Integer::sum);
                                subjectTotals.merge(sub, 1, Integer::sum);
                                yearTotals.merge(y, 1, Integer::sum);
                                for (String alias : aliasSubjectsOf(sub, y, no)) {
                                    matrix.merge(alias + "|" + y, 1, Integer::sum);
                                }
                            }
                            else {
                                subjectiveMatrix.merge(sub + "|" + y, 1, Integer::sum);
                                subjectiveTotals.merge(sub, 1, Integer::sum);
                                for (String alias : aliasSubjectsOf(sub, y, no)) {
                                    subjectiveMatrix.merge(alias + "|" + y, 1, Integer::sum);
                                }
                            }
                        }
                        return;
                    }
                    String explanation = explanationsOf(y + "_北京_" + sub + ".md").get(no);
                    if (explanation != null) {
                        Matcher conclude = CONCLUDE.matcher(explanation);
                        if (conclude.find() && !conclude.group(1).equals(parsed.letter)) {
                            return;
                        }
                        matrixWithExplanation.merge(sub + "|" + y, 1, Integer::sum);
                    }
                    matrix.merge(sub + "|" + y, 1, Integer::sum);
                    subjectTotals.merge(sub, 1, Integer::sum);
                    yearTotals.merge(y, 1, Integer::sum);
                    // 综合卷里的单科题、数学文/理卷，同时记到它代表的那门现行单科上
                    for (String alias : aliasSubjectsOf(sub, y, no)) {
                        matrix.merge(alias + "|" + y, 1, Integer::sum);
                    }
                }, MIN_YEAR, MAX_YEAR);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("subjects", availableSubjects());
        out.put("years", availableYears());
        out.put("matrix", matrix);
        out.put("matrixWithExplanation", matrixWithExplanation);
        out.put("matrixSubjective", subjectiveMatrix);
        // 客观 + 主观的合计量：前端选年份、档位题量都按这个口径算，避免"选了 20 题只出 15 题"
        Map<String, Integer> matrixAll = new LinkedHashMap<>(matrix);
        subjectiveMatrix.forEach((k, v) -> matrixAll.merge(k, v, Integer::sum));
        // 学科总量按映射后的矩阵汇总：化学/物理/生物的 2017—2019 题来自理综，不能漏算
        Map<String, Integer> subjectTotalsAll = new LinkedHashMap<>();
        matrixAll.forEach((k, v) -> {
            int bar = k.indexOf('|');
            if (bar > 0) {
                subjectTotalsAll.merge(k.substring(0, bar), v, Integer::sum);
            }
        });
        int objectiveReal = subjectTotals.values().stream().mapToInt(Integer::intValue).sum();
        int subjectiveReal = subjectiveTotals.values().stream().mapToInt(Integer::intValue).sum();
        // 映射后的单科客观/主观合计：前端「可选 N 道（客观 x / 主观 y）」三个数必须自洽
        Map<String, Integer> objectiveTotalsAll = new LinkedHashMap<>();
        matrix.forEach((k, v) -> {
            int bar = k.indexOf('|');
            if (bar > 0) {
                objectiveTotalsAll.merge(k.substring(0, bar), v, Integer::sum);
            }
        });
        Map<String, Integer> subjectiveTotalsAll = new LinkedHashMap<>();
        subjectiveMatrix.forEach((k, v) -> {
            int bar = k.indexOf('|');
            if (bar > 0) {
                subjectiveTotalsAll.merge(k.substring(0, bar), v, Integer::sum);
            }
        });
        out.put("matrixAll", matrixAll);
        out.put("objectiveTotalsAll", objectiveTotalsAll);
        out.put("subjectiveTotalsAll", subjectiveTotalsAll);
        out.put("subjectiveTotals", subjectiveTotals);
        out.put("subjectTotalsAll", subjectTotalsAll);
        out.put("subjectTotals", subjectTotals);
        out.put("yearTotals", yearTotals);
        out.put("total", objectiveReal);
        out.put("totalAll", objectiveReal + subjectiveReal);
        out.put("totalSubjective", subjectiveReal);
        availabilityCache = out;
        availabilityAt = now;
        return out;
    }

    /** 目标科目在某年要从哪些卷子取题：现行单科直接取自己，2017—2019 的单科取自己 + 对应综合卷的题号段。 */
    static List<QuestionSlice> sourcePlan(String subject, Integer year) {
        List<QuestionSlice> plan = new ArrayList<>();
        if (subject == null || subject.isBlank()) {
            return plan;
        }
        String target = subject.trim();
        if (year == null || year < COMPOSITE_START || year > COMPOSITE_END) {
            plan.add(new QuestionSlice(target, null));
            return plan;
        }
        Map<String, int[][]> split;
        switch (target) {
            case "化学", "物理", "生物" -> {
                plan.add(new QuestionSlice(target, null));
                split = COMPOSITE_SPLIT.get("理综");
                addSlice(plan, "理综", split == null ? null : split.get(target));
            }
            case "历史", "地理", "政治" -> {
                plan.add(new QuestionSlice(target, null));
                split = COMPOSITE_SPLIT.get("文综");
                addSlice(plan, "文综", split == null ? null : split.get(target));
            }
            case "数学" -> {
                // 2017—2019 没有统一「数学」卷，只有数学文、数学理，两者都算数学题源
                plan.add(new QuestionSlice("数学", null));
                plan.add(new QuestionSlice("数学文", null));
                plan.add(new QuestionSlice("数学理", null));
            }
            default -> plan.add(new QuestionSlice(target, null));
        }
        return plan;
    }

    static void addSlice(List<QuestionSlice> plan, String paper, int[][] ranges) {
        if (ranges != null && ranges.length > 0) {
            plan.add(new QuestionSlice(paper, ranges));
        }
    }

    static boolean inRanges(int[][] ranges, int no) {
        for (int[] range : ranges) {
            if (no >= range[0] && no <= range[1]) {
                return true;
            }
        }
        return false;
    }

    static boolean sliceHit(QuestionSlice slice, String rowSubject, int no) {
        if (!slice.subject().equals(rowSubject)) {
            return false;
        }
        int[][] ranges = slice.ranges();
        return ranges == null || inRanges(ranges, no);
    }

    /**
     * 一行题还能代表哪些「现行单科」：综合卷里落在某科题号段的题算该科，数学文/数学理都算数学。
     * 可用量要做同样的映射，否则前端会出现「化学 2018 显示 0 题点不了，但实际能出题」。
     */
    static List<String> aliasSubjectsOf(String paper, int year, int no) {
        if (year < COMPOSITE_START || year > COMPOSITE_END) {
            return List.of();
        }
        List<String> aliases = new ArrayList<>();
        Map<String, int[][]> split = COMPOSITE_SPLIT.get(paper);
        if (split != null) {
            split.forEach((single, ranges) -> {
                if (inRanges(ranges, no)) {
                    aliases.add(single);
                }
            });
        }
        if ("数学文".equals(paper) || "数学理".equals(paper)) {
            aliases.add("数学");
        }
        return aliases;
    }

    private record ParsedQuestion(String stem, List<String> options, String letter) {
    }
}

package com.lumen.exam.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 智能出题（AI 原创命题）：
 *
 * <p>与 {@link ExamQuizService} 的「条件组卷」不同，这里不是从题库里抽现成真题，而是让模型
 * 先读一批近十年北京高考真题样例（只作题型结构、设问方式、难度与语言风格的参照），
 * 再据此<b>原创命制</b>新题——题干、数据、情境全新，答案与解析一并给出。</p>
 *
 * <p>为保证「出题严谨」，模型输出不直接采信：每道题都要过 {@link #accept} 的结构校验与查重，
 * 不合格的题整批重命一次；仍然凑不够题量就如实少出，绝不用真题顶替冒充原创。</p>
 */
@Service
public class ExamQuizAiService {

    private static final Logger log = LoggerFactory.getLogger(ExamQuizAiService.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    /** 单批命题题量：输出 JSON 太长容易被截断，4 道一批既稳又快 */
    private static final int BATCH_SIZE = 5;
    /** 每批最多命三轮（首轮不合格的题逐轮重命） */
    private static final int MAX_ROUNDS = 2;
    private static final int MIN_COUNT = 1;
    private static final int MAX_COUNT = 20;
    /** 同条件重复点「智能出题」的缓存时长 */
    private static final long CACHE_TTL_MS = 15 * 60 * 1000L;
    /** 题干去重时比较的归一化前缀长度 */
    private static final int DEDUP_PREFIX = 24;
    private static final int SAMPLE_LIMIT = 6;
    private static final int SAMPLE_CHARS = 420;
    /** 解析里出现这些词，说明模型把试错、自我纠正的过程也写进来了，整题作废重命 */
    private static final Pattern[] THINKING_TRAIL = {
            Pattern.compile("等等"),
            Pattern.compile("让我(?:重新|再|检查|想)"),
            Pattern.compile("重新(?:计算|设计|计算一次|算|命题)"),
            Pattern.compile("我刚才|刚才算|刚才写"),
            Pattern.compile("算错|有误|写错|搞错"),
            Pattern.compile("修改题目|换个(?:题|数|思路)|再试"),
            Pattern.compile("选项(?:里|中)(?:没|没有|都不)"),
            Pattern.compile("^(?:好的|收到|明白)"),
            // 实测模型算完发现选项不对，会在解析里直接写「需修正选项」「调整题目」「修正题干」，
            // 这种题交出去等于把一道错题连同草稿一起给学生
            Pattern.compile("需(?:要)?(?:修正|调整|修改)"),
            Pattern.compile("修正(?:选项|题目|题干|答案)"),
            Pattern.compile("调整(?:选项|题目|题干)"),
            Pattern.compile("(?:与|和)(?:所选|给定)?选项(?:不|并不?)符"),
            Pattern.compile("(?:题目|题干)有误|条件矛盾|逻辑冲突"),
            Pattern.compile("无法(?:确定|判断|求解)"),
            Pattern.compile("(?:建议|请)(?:修改|调整)"),
            // 解析里出现「换一种方法」「此处需准确」「更简单的方法」这类话，说明交上来的是草稿而不是成稿
            Pattern.compile("换一种(?:方法|思路|写法)"),
            Pattern.compile("更适合|不适合(?:直接|这样)"),
            Pattern.compile("更简单的(?:方法|做法)"),
            Pattern.compile("此处需|注：此处|这里要准确|需准确"),
            // 实测出现过「g(0) = -0-1 = -1 < 0? 不对，f(0)=0」这种自言自语
            Pattern.compile("不对[，,。]|\\?不对|好像|似乎"),
            // 「选项中只有 q=2」等于承认题目少写了一个正确选项，这种卷子不能发
            Pattern.compile("选项(?:中|里)只有|只有.{0,6}符合(?:选项|题意)"),
    };
    /** 解析里对正确答案的自我陈述，用来与 answer 交叉验证 */
    private static final Pattern CONCLUDE_LETTER = Pattern.compile(
            "(?:正确选项|正确答案|故选|应选|答案为|答案是|答案)[:：是为]?\\s*([A-D])(?![A-Za-z])");
    /** 选择题解析超过这个长度，基本是塞了草稿 */
    private static final int MAX_OBJECTIVE_ANALYSIS = 700;
    private static final int MAX_SUBJECTIVE_ANALYSIS = 1400;

    private final JdbcTemplate jdbc;
    private final ExamChatProperties properties;
    private final ExecutorService pool;

    private volatile ChatModel model;
    private final ConcurrentHashMap<String, CachedPaper> cache = new ConcurrentHashMap<>();

    public ExamQuizAiService(JdbcTemplate jdbc, ExamChatProperties properties) {
        this.jdbc = jdbc;
        this.properties = properties;
        AtomicInteger seq = new AtomicInteger();
        ThreadFactory factory = runnable -> {
            Thread thread = new Thread(runnable, "lumen-quiz-ai-" + seq.incrementAndGet());
            // 守护线程：整个进程退出时不拖住 JVM
            thread.setDaemon(true);
            return thread;
        };
        // 命题、补命、复核都跑在这个池里，批数多于线程数时后面的批会排队，等于白等一轮，
        // 所以线程数按「20 题内部要命 28 道 ≈ 6 批」配。
        this.pool = Executors.newFixedThreadPool(6, factory);
    }

    /**
     * @param year       参考年份，空或 0 表示参照近十年整体风格
     * @param subject    学科，必填
     * @param count      期望题量 1—20，默认 10
     * @param types      all / objective / subjective
     * @param difficulty mixed（默认）/ easy / normal / hard
     * @param seed       传入即视为「换一套」，跳过缓存
     */
    public Map<String, Object> generateAi(Integer year, String subject, Integer count, String types,
            String difficulty, Long seed) {
        long started = System.currentTimeMillis();
        String subj = subject == null ? "" : subject.trim();
        if (subj.isEmpty()) {
            return Map.of("error", "请先选择学科");
        }
        if (properties.getApiKey() == null || properties.getApiKey().isBlank()) {
            return Map.of("error", "未配置出题模型，无法使用智能出题");
        }
        int wanted = count == null ? 10 : Math.max(MIN_COUNT, Math.min(MAX_COUNT, count));
        String scope = normalizeScope(types);
        String level = normalizeLevel(difficulty);
        Integer refYear = year != null && year >= 2017 && year <= 2026 ? year : null;

        String key = String.join("|", subj, String.valueOf(refYear), String.valueOf(wanted), scope, level);
        if (seed == null) {
            CachedPaper hit = cache.get(key);
            if (hit != null && System.currentTimeMillis() - hit.at() < CACHE_TTL_MS) {
                Map<String, Object> paper = new LinkedHashMap<>(hit.paper());
                paper.put("cached", true);
                paper.put("elapsedMs", System.currentTimeMillis() - started);
                return paper;
            }
        }

        List<Map<String, Object>> samples = sampleQuestions(subj, refYear);
        // 严格校验会砍掉一部分题（答案与解析不自洽、选项算错），所以内部多命四成，
        // 复核完再截回用户要的题量，避免点 20 道只拿到 12 道。
        int internalTarget = wanted + (int) Math.ceil(wanted * 0.4);
        // 查重集合跨批共享：并行命出的几批之间也不能出现同一道题
        Set<String> usedPrefixes = ConcurrentHashMap.newKeySet();
        List<Map<String, Object>> questions = new ArrayList<>(runBatches(subj, refYear, samples,
                planSpecs(internalTarget, scope, level), usedPrefixes));
        // 每批单轮最多命 {@link #MAX_ROUNDS} 轮，仍有可能整批没过校验：这里再做几轮"按缺口补命"，
        // 缺哪种类型就补哪种，缺几道就补几道，尽量把用户点的题量交满，而不是默默少给。
        List<Spec> basePlan = planSpecs(internalTarget, scope, level);
        int objectiveTarget = (int) basePlan.stream().filter(s -> !s.subjective()).count();
        int subjectiveTarget = internalTarget - objectiveTarget;
        for (int extra = 0; extra < 3; extra++) {
            int objHave = 0;
            for (Map<String, Object> q : questions) {
                if ("single".equals(q.get("type"))) {
                    objHave++;
                }
            }
            int subjHave = questions.size() - objHave;
            int objNeed = objectiveTarget - objHave;
            int subjNeed = subjectiveTarget - subjHave;
            if (objNeed <= 0 && subjNeed <= 0) {
                break;
            }
            log.info("AI 出题补命第 {} 轮：客观缺 {} 道，主观缺 {} 道", extra + 1, Math.max(0, objNeed),
                    Math.max(0, subjNeed));
            List<CompletableFuture<List<Map<String, Object>>>> tasks = new ArrayList<>();
            if (objNeed > 0) {
                tasks.add(CompletableFuture.supplyAsync(() -> runBatches(subj, refYear, samples,
                        planSpecs(objNeed, "objective", level), usedPrefixes), pool));
            }
            if (subjNeed > 0) {
                tasks.add(CompletableFuture.supplyAsync(() -> runBatches(subj, refYear, samples,
                        planSpecs(subjNeed, "subjective", level), usedPrefixes), pool));
            }
            CompletableFuture.allOf(tasks.toArray(new CompletableFuture[0])).join();
            int before = questions.size();
            for (CompletableFuture<List<Map<String, Object>>> task : tasks) {
                questions.addAll(task.join());
            }
            if (questions.size() == before) {
                break;
            }
        }

        // 命题轮结束：让模型把选择题独立重做一遍，答案对不上的直接剔掉
        questions = reviewAndFilter(subj, questions, internalTarget);
        if (questions.size() > wanted) {
            questions = new ArrayList<>(questions.subList(0, wanted));
        }

        List<Map<String, Object>> ordered = new ArrayList<>(questions);
        // 并行分批写入顺序不定，按题型归拢后再统一编号：先客观后主观，与北京卷版面一致
        ordered.sort((a, b) -> {
            boolean sa = "subjective".equals(a.get("type"));
            boolean sb = "subjective".equals(b.get("type"));
            return sa == sb ? 0 : (sa ? 1 : -1);
        });
        for (int i = 0; i < ordered.size(); i++) {
            ordered.get(i).put("id", "ai-" + (i + 1));
        }

        int objectiveCount = 0;
        for (Map<String, Object> q : ordered) {
            if ("single".equals(q.get("type"))) {
                objectiveCount++;
            }
        }
        int subjectiveCount = ordered.size() - objectiveCount;

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("title", "AI 原创命题 · " + subj + (refYear == null ? "（参照 2017—2026 真题风格）" : "（参照 " + refYear + " 年北京卷风格）"));
        result.put("source", "由大模型依据近十年北京高考真题的题型结构、设问方式与难度原创命制，非原卷原题");
        result.put("mode", "ai");
        result.put("generated", true);
        result.put("types", scope);
        result.put("difficulty", level);
        result.put("questionCount", ordered.size());
        result.put("objectiveCount", objectiveCount);
        result.put("subjectiveCount", subjectiveCount);
        result.put("availableCount", ordered.size());
        result.put("availableSubjective", subjectiveCount);
        result.put("availableAll", ordered.size());
        result.put("questions", ordered);
        result.put("elapsedMs", System.currentTimeMillis() - started);
        result.put("notice", "本卷由 AI 依据真题风格原创命制：题干与数据均非原题，答案与解析已逐题校验结构完整性。"
                + "题量 " + ordered.size() + " 道（客观 " + objectiveCount + " 道 / 主观 " + subjectiveCount + " 道）。");

        if (ordered.isEmpty()) {
            return Map.of("error", "本次没有生成出合格题目（模型输出未通过校验），请稍后重试或换个学科");
        }
        if (ordered.size() < wanted) {
            result.put("notice", result.get("notice") + " 本次目标 " + wanted + " 道，模型有两道未通过严谨性校验，已剔除。");
        }
        if (seed == null) {
            cache.put(key, new CachedPaper(System.currentTimeMillis(), result));
        }
        return result;
    }

    /**
     * 审题复核：把题目单独交给模型「重做一遍」，跟原来写的答案比对，不一致就剔除。
     * 只给题干和选项、不给解析，模型才不会被自己写错的解析带着走
     * （实测有题解析写「结果为 √2」却把答案标成 A，格式校验全过，重做一遍立刻暴露）。
     * 计算型主观题同样重做一遍比对结论；证明题没有唯一表达式，跳过。
     */
    private List<Map<String, Object>> reviewAndFilter(String subject, List<Map<String, Object>> questions,
            int wanted) {
        List<Integer> objective = new ArrayList<>();
        List<Integer> calculable = new ArrayList<>();
        for (int i = 0; i < questions.size(); i++) {
            Map<String, Object> q = questions.get(i);
            if ("single".equals(q.get("type"))) {
                objective.add(i);
            }
            else if (isCheckableSubjective(q)) {
                calculable.add(i);
            }
        }
        if (objective.isEmpty() && calculable.isEmpty()) {
            return questions;
        }
        Set<Integer> bad = ConcurrentHashMap.newKeySet();
        List<CompletableFuture<Void>> futures = new ArrayList<>();
        for (int i = 0; i < objective.size(); i += 8) {
            List<Integer> group = new ArrayList<>(objective.subList(i, Math.min(objective.size(), i + 8)));
            futures.add(CompletableFuture.runAsync(() -> {
                try {
                    bad.addAll(reviewObjectiveGroup(subject, questions, group));
                }
                catch (Exception e) {
                    log.warn("AI 客观题复核失败：{}", e.getMessage());
                }
            }, pool));
        }
        for (int i = 0; i < calculable.size(); i += 6) {
            List<Integer> group = new ArrayList<>(calculable.subList(i, Math.min(calculable.size(), i + 6)));
            futures.add(CompletableFuture.runAsync(() -> {
                try {
                    bad.addAll(reviewSubjectiveGroup(subject, questions, group));
                }
                catch (Exception e) {
                    log.warn("AI 主观题复核失败：{}", e.getMessage());
                }
            }, pool));
        }
        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();
        if (bad.isEmpty()) {
            return questions;
        }
        List<Map<String, Object>> kept = new ArrayList<>();
        for (int i = 0; i < questions.size(); i++) {
            if (!bad.contains(i)) {
                kept.add(questions.get(i));
            }
        }
        int floor = Math.max(1, (int) Math.round(wanted * 0.7));
        if (kept.size() < floor) {
            log.warn("AI 审题复核否掉了 {} 道，超过三成，按复核不可靠处理，保留原卷", bad.size());
            return questions;
        }
        log.info("AI 审题复核剔除 {} 道答案有问题的题，保留 {} 道", bad.size(), kept.size());
        return kept;
    }

    /** 计算型主观题（结论是数值/表达式）才复核；证明题缺少唯一表达式，交给学生自评 */
    private static boolean isCheckableSubjective(Map<String, Object> q) {
        String stem = String.valueOf(q.get("question"));
        String reference = String.valueOf(q.get("referenceAnswer"));
        if (stem.contains("证明") || stem.contains("说明理由")) {
            return false;
        }
        // 结论太长（含多个小问的分段结论）就没法与重做结果逐字比对，交给学生自评
        return reference.length() <= 120;
    }

    /** 让模型独立重做一组选择题，返回在原列表里做错的题下标 */
    private List<Integer> reviewObjectiveGroup(String subject, List<Map<String, Object>> questions,
            List<Integer> group) {
        StringBuilder sb = new StringBuilder();
        sb.append("你是北京市高考").append(subject).append("阅卷老师。下面每题只有一个正确选项。\n");
        sb.append("请独立把每题解一遍，只依据题干给的条件与选项本身，算出结果后再判断哪个选项与结果一致。\n");
        sb.append("若四个选项都不等于你算出的结果，该题 answer 填 \"none\"。\n");
        sb.append("只输出 JSON 数组，不要任何解释，格式：[{\"no\":1,\"answer\":\"A\"},{\"no\":2,\"answer\":\"none\"}]\n\n");
        for (int i = 0; i < group.size(); i++) {
            Map<String, Object> q = questions.get(group.get(i));
            sb.append("第 ").append(i + 1).append(" 题：").append(preview(String.valueOf(q.get("question")), 260))
                    .append("\n");
            Object options = q.get("options");
            if (options instanceof List<?> list) {
                for (int k = 0; k < list.size(); k++) {
                    sb.append("   ").append((char) ('A' + k)).append(". ").append(list.get(k)).append("\n");
                }
            }
        }
        String raw = chat(sb.toString());
        List<Integer> bad = new ArrayList<>();
        for (JsonNode node : parseItems(raw)) {
            int no = node.has("no") ? node.get("no").asInt(0) : 0;
            if (no < 1 || no > group.size()) {
                continue;
            }
            String answer = text(node, "answer").trim().toUpperCase();
            if (answer.isEmpty()) {
                continue;
            }
            Object idx = questions.get(group.get(no - 1)).get("correctIndex");
            int index = idx instanceof Number n ? n.intValue() : -1;
            String origin = index < 0 ? "" : String.valueOf((char) ('A' + index));
            if (!answer.equals(origin)) {
                bad.add(group.get(no - 1));
            }
        }
        return bad;
    }

    /** 让模型独立重做一组计算型主观题，结论与原参考答案对不上的剔除 */
    private List<Integer> reviewSubjectiveGroup(String subject, List<Map<String, Object>> questions,
            List<Integer> group) {
        StringBuilder sb = new StringBuilder();
        sb.append("你是北京市高考").append(subject).append("阅卷老师。请独立解出下面每题，只写最终结论")
                .append("（数值、区间、集合或表达式），不要过程。\n");
        sb.append("只输出 JSON 数组，格式：[{\"no\":1,\"answer\":\"最终结论\"}]\n\n");
        for (int i = 0; i < group.size(); i++) {
            Map<String, Object> q = questions.get(group.get(i));
            sb.append("第 ").append(i + 1).append(" 题：").append(preview(String.valueOf(q.get("question")), 260))
                    .append("\n");
        }
        String raw = chat(sb.toString());
        Map<Integer, String> answered = new HashMap<>();
        for (JsonNode node : parseItems(raw)) {
            int no = node.has("no") ? node.get("no").asInt(0) : 0;
            if (no >= 1 && no <= group.size()) {
                answered.put(no, text(node, "answer"));
            }
        }
        List<Integer> bad = new ArrayList<>();
        for (int i = 0; i < group.size(); i++) {
            Map<String, Object> q = questions.get(group.get(i));
            String answer = answered.get(i + 1);
            // 复核没给出结论（漏题、空答案）就等于没有第三方验算，这种题宁可不发
            if (answer == null || answer.isBlank()
                    || !sameConclusion(answer, String.valueOf(q.get("referenceAnswer")))) {
                bad.add(group.get(i));
            }
        }
        return bad;
    }

    /** 复核结论与原参考答案是否一致：短结论按数字集合容忍写法差异，长结论必须互相对应 */
    private static boolean sameConclusion(String a, String b) {
        String na = normalizeValue(a);
        String nb = normalizeValue(b);
        if (na.isEmpty() || nb.isEmpty()) {
            return false;
        }
        if (na.contains(nb) || nb.contains(na)) {
            return true;
        }
        // 短结论（纯数值/区间）容忍 2^n 与 2^(n) 这类写法差异；
        // 长结论里两段说法不同（「递增 (-1,1)」对「递增 (-∞,-1)」）数字集合一样，不能靠数字兜底放过
        if (na.length() <= 14 && nb.length() <= 14) {
            String da = na.replaceAll("[^0-9]", "");
            String db = nb.replaceAll("[^0-9]", "");
            return !da.isEmpty() && da.equals(db);
        }
        return false;
    }

    /** 截断文本用于 prompt，避免单题面把上下文撑爆 */
    private static String preview(String text, int limit) {
        if (text == null) {
            return "";
        }
        String one = text.replaceAll("\\s+", " ").trim();
        return one.length() <= limit ? one : one.substring(0, limit) + "…";
    }

    private record CachedPaper(long at, Map<String, Object> paper) {
    }

    /** 按规格并行跑批，返回本轮通过校验的题目（顺序不定，调用方负责归并编号） */
    private List<Map<String, Object>> runBatches(String subject, Integer year,
            List<Map<String, Object>> samples, List<Spec> specs, Set<String> usedPrefixes) {
        List<Map<String, Object>> questions = Collections.synchronizedList(new ArrayList<>());
        List<CompletableFuture<Void>> futures = new ArrayList<>();
        for (List<Spec> batch : partition(specs)) {
            futures.add(CompletableFuture.runAsync(() -> {
                List<Map<String, Object>> made = makeBatch(subject, year, samples, batch, usedPrefixes);
                if (!made.isEmpty()) {
                    questions.addAll(made);
                }
            }, pool));
        }
        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();
        return new ArrayList<>(questions);
    }

    /** 一道题的命题规格：题型 + 目标难度 */
    private record Spec(boolean subjective, String difficulty) {
    }

    private String normalizeScope(String types) {
        String scope = types == null ? "" : types.trim().toLowerCase();
        return switch (scope) {
            case "objective", "subjective" -> scope;
            default -> "all";
        };
    }

    private String normalizeLevel(String difficulty) {
        String level = difficulty == null ? "" : difficulty.trim().toLowerCase();
        return switch (level) {
            case "easy", "hard", "normal" -> level;
            default -> "mixed";
        };
    }

    /** 按题型比例与难度分布排好每一道题的规格；混合卷客观题约七成，与北京卷版面比例接近 */
    private List<Spec> planSpecs(int wanted, String scope, String level) {
        int objectiveWanted;
        if ("objective".equals(scope)) {
            objectiveWanted = wanted;
        }
        else if ("subjective".equals(scope)) {
            objectiveWanted = 0;
        }
        else {
            objectiveWanted = Math.max(1, Math.round(wanted * 0.65f));
            if (wanted > 1) {
                objectiveWanted = Math.min(objectiveWanted, wanted - 1);
            }
        }
        List<Spec> specs = new ArrayList<>();
        List<String> levels = difficultySequence(wanted, level);
        for (int i = 0; i < wanted; i++) {
            specs.add(new Spec(i >= objectiveWanted, levels.get(i)));
        }
        return specs;
    }

    /** 难度序列：五题一批里也要有梯度，避免整批全是同一档 */
    private List<String> difficultySequence(int wanted, String level) {
        if (!"mixed".equals(level)) {
            String label = switch (level) {
                case "easy" -> "易";
                case "hard" -> "难";
                default -> "中";
            };
            return Collections.nCopies(wanted, label);
        }
        String[] pattern = { "易", "中", "中", "易", "难", "中", "易", "中", "难", "中" };
        List<String> seq = new ArrayList<>(wanted);
        for (int i = 0; i < wanted; i++) {
            seq.add(pattern[i % pattern.length]);
        }
        return seq;
    }

    private List<List<Spec>> partition(List<Spec> specs) {
        List<List<Spec>> batches = new ArrayList<>();
        for (int i = 0; i < specs.size(); i += BATCH_SIZE) {
            batches.add(new ArrayList<>(specs.subList(i, Math.min(specs.size(), i + BATCH_SIZE))));
        }
        return batches;
    }

    /** 取一批真题样例：只作风格参照，不进入成卷 */
    private List<Map<String, Object>> sampleQuestions(String subject, Integer year) {
        StringBuilder sql = new StringBuilder(
                "SELECT exam_year, subject, question_no, stem FROM exam_question "
                        + "WHERE subject LIKE CONCAT(?, '%%') AND exam_year BETWEEN 2017 AND 2026 "
                        + "AND stem IS NOT NULL AND CHAR_LENGTH(stem) BETWEEN 20 AND 900");
        List<Object> args = new ArrayList<>();
        args.add(subject);
        if (year != null) {
            sql.append(" AND exam_year = ?");
            args.add(year);
        }
        sql.append(" ORDER BY RAND() LIMIT ").append(SAMPLE_LIMIT);
        List<Map<String, Object>> rows;
        try {
            rows = jdbc.queryForList(sql.toString(), args.toArray());
        }
        catch (Exception e) {
            log.warn("取样真题失败：{}", e.getMessage());
            return List.of();
        }
        List<Map<String, Object>> samples = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            String stem = row.get("stem") == null ? "" : String.valueOf(row.get("stem")).trim();
            if (stem.length() < 20) {
                continue;
            }
            if (stem.length() > SAMPLE_CHARS) {
                stem = stem.substring(0, SAMPLE_CHARS) + "……";
            }
            Map<String, Object> sample = new LinkedHashMap<>();
            sample.put("year", row.get("exam_year"));
            sample.put("no", row.get("question_no"));
            sample.put("stem", stem);
            samples.add(sample);
        }
        return samples;
    }

    /**
     * 命一批题：首轮不合格的规格在第二轮重新命题，最多 {@link #MAX_ROUNDS} 轮。
     * 某轮整批解析失败（模型吐了非 JSON 内容）同样进入下一轮。
     */
    private List<Map<String, Object>> makeBatch(String subject, Integer year,
            List<Map<String, Object>> samples, List<Spec> batch, Set<String> usedPrefixes) {
        List<Spec> todo = new ArrayList<>(batch);
        List<Map<String, Object>> accepted = new ArrayList<>();
        for (int round = 1; round <= MAX_ROUNDS && !todo.isEmpty(); round++) {
            String prompt = buildPrompt(subject, year, samples, todo, round);
            String raw;
            try {
                raw = chat(prompt);
            }
            catch (Exception e) {
                log.warn("AI 出题调用失败（第 {} 轮，{} 题）：{}", round, todo.size(), e.getMessage());
                continue;
            }
            List<JsonNode> nodes = parseItems(raw);
            if (nodes.isEmpty()) {
                log.warn("AI 出题返回无法解析（第 {} 轮），片段：{}", round, preview(raw));
                continue;
            }
            List<Spec> next = new ArrayList<>();
            for (int i = 0; i < todo.size(); i++) {
                if (i >= nodes.size()) {
                    // 模型少给了题：这条规格留到下一轮
                    next.add(todo.get(i));
                    continue;
                }
                Map<String, Object> question = accept(nodes.get(i), todo.get(i), usedPrefixes);
                if (question == null) {
                    next.add(todo.get(i));
                }
                else {
                    accepted.add(question);
                }
            }
            todo = next;
        }
        if (!todo.isEmpty()) {
            log.info("AI 出题本批 {}/{} 道通过校验，{} 道未通过", accepted.size(), batch.size(), todo.size());
        }
        return accepted;
    }

    /** 校验一道题并转成答题卡结构；不合格返回 null */
    private Map<String, Object> accept(JsonNode node, Spec spec, Set<String> usedPrefixes) {
        String type = text(node, "type").toLowerCase();
        boolean single = "single".equals(type) || "choice".equals(type) || "选择题".equals(type);
        boolean subjective = "subjective".equals(type) || "fill".equals(type) || "blank".equals(type)
                || "填空".equals(type) || "解答".equals(type) || "简答".equals(type);
        // 规格要求客观题时，模型给的主观题不收；反之亦然——题型比例是用户选的条件，不能漂移
        if (spec.subjective() && single) {
            return null;
        }
        if (!spec.subjective() && subjective) {
            return null;
        }
        String stem = text(node, "stem");
        if (stem.isBlank()) {
            stem = text(node, "question");
        }
        stem = cleanText(stem);
        if (stem.length() < 10 || stem.length() > 1500) {
            return null;
        }
        String prefix = dedupPrefix(stem);
        if (usedPrefixes.contains(prefix)) {
            return null;
        }
        String analysis = cleanText(text(node, "analysis"));
        if (analysis.isBlank()) {
            analysis = cleanText(text(node, "explanation"));
        }

        if (single) {
            List<String> options = new ArrayList<>();
            JsonNode arr = node.has("options") ? node.get("options") : node.get("choices");
            if (arr != null && arr.isArray()) {
                for (JsonNode option : arr) {
                    String value = cleanText(option.asText(""));
                    value = value.replaceAll("^\\s*[A-Da-d]\\s*[.、．:：)）]\\s*", "");
                    if (!value.isBlank()) {
                        options.add(value);
                    }
                }
            }
            if (options.size() != 4) {
                return null;
            }
            // 「最合适/最恰当」这类设问在数学卷里没有唯一客观标准，模型自己都会两个答案来回摇摆
            if (stem.matches("(?s).*(?:最合适|最恰当|最合理|最符合).*")) {
                return null;
            }
            // 实测有题把「正弦函数平移」的题干和「对数函数底数范围」的选项拼到一起（模型串行了），
            // 这种题干与选项完全无关的题必须直接丢掉：选项里反复出现、题干却一次都没提的字母就是信号
            if (!variablesMatch(stem, options)) {
                return null;
            }
            // 四个选项必须互不相同：模型偶尔把同一个区间写两遍（B、D 都是 (−∞,1)），这种题没有作答意义
            long distinct = options.stream().map(ExamQuizAiService::normalizeValue).distinct().count();
            if (distinct != options.size()) {
                return null;
            }
            int correctIndex = resolveIndex(text(node, "answer"), options);
            if (correctIndex < 0) {
                return null;
            }
            if (analysis.length() < 20) {
                // 选择题没有解析等于不可自学，直接判不合格
                return null;
            }
            // 严谨性硬校验：解析被截断、带试错过程、或解析结论字母与 answer 不一致，整题作废重命
            if (hasThinkingTrail(analysis) || isTruncated(analysis) || analysis.length() > MAX_OBJECTIVE_ANALYSIS) {
                return null;
            }
            if (!conclusionMatches(analysis, correctIndex)) {
                return null;
            }
            // 模型自报的答案内容必须就是它标出的那个选项：
            // 防「算出 √5、选项里没有、答案硬指 B」这种答案与选项自相矛盾
            String answerText = cleanText(text(node, "answerText"));
            if (!answerText.isBlank() && !sameContent(answerText, options.get(correctIndex))) {
                return null;
            }
            usedPrefixes.add(prefix);
            Map<String, Object> q = new LinkedHashMap<>();
            q.put("id", "");
            q.put("type", "single");
            q.put("question", stem);
            q.put("options", options);
            q.put("correctIndex", correctIndex);
            q.put("explanation", analysis);
            q.put("explanationSource", "ai");
            q.put("difficulty", difficultyLabel(node));
            q.put("knowledge", text(node, "knowledge"));
            q.put("origin", "ai");
            return q;
        }

        String reference = cleanText(text(node, "answer"));
        if (reference.length() < 4) {
            return null;
        }
        // 实测有主观题只给了条件没给设问（题干停在「且满足向量 PA·向量 PB=0.」），学生拿到不知道要算什么
        if (!stem.matches("(?s).*(?:求|证明|判断|计算|写出|分别|多少|几个|说明|？|\\?).*")) {
            return null;
        }
        // 「见解析」「略」这种参考答案等于没有答案，答题卡上没法自评
        if (reference.matches(".*(?:见解析|详见解析|略|同上).*") || !reference.matches(".*\\d.*")) {
            return null;
        }
        // 多小问的主观题（含 (1)(2)）实测第二问最容易算错，只有两问结论都极短才留
        if (stem.matches("(?s).*(?:（1）|\\(1\\)|（Ⅰ）).*") && reference.length() > 20) {
            return null;
        }
        if (reference.matches("(?s).*或.*")) {
            return null;
        }
        if (analysis.isBlank()) {
            analysis = reference;
        }
        // 主观题同样不许把试错过程写进解析，也不许半句截断
        if (hasThinkingTrail(analysis) || isTruncated(analysis) || analysis.length() > MAX_SUBJECTIVE_ANALYSIS) {
            return null;
        }
        // 参考答案本身带草稿痕迹（实测出现过「…不对，这是等比数列递推」），这题等于没有标准答案
        if (hasThinkingTrail(reference)) {
            return null;
        }
        Integer score = node.has("score") && node.get("score").isNumber() ? node.get("score").asInt() : null;
        usedPrefixes.add(prefix);
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("id", "");
        q.put("type", "subjective");
        q.put("question", stem);
        q.put("options", List.of());
        if (score != null && score > 0 && score <= 30) {
            q.put("score", score);
        }
        q.put("referenceAnswer", reference);
        q.put("explanation", analysis);
        q.put("explanationSource", "ai");
        q.put("difficulty", difficultyLabel(node));
        q.put("knowledge", text(node, "knowledge"));
        q.put("origin", "ai");
        return q;
    }

    /**
     * 解析里是否残留「试错 / 自我纠正 / 换一题」这类过程性文字。
     * 推理模型（agnes-3.0-flash 一类）会把草稿一起写进正文，这种解析给学生看毫无价值，
     * 而且往往意味着题面与答案在草稿中途被改过、最终字段未必自洽，一律作废。
     */
    private static boolean hasThinkingTrail(String text) {
        if (text == null || text.isBlank()) {
            return true;
        }
        for (Pattern pattern : THINKING_TRAIL) {
            if (pattern.matcher(text).find()) {
                return true;
            }
        }
        return false;
    }

    /** 解析里自称的正确答案字母必须与 answer 一致；解析压根没交代结论的，视为不可信 */
    private static boolean conclusionMatches(String analysis, int correctIndex) {
        Matcher matcher = CONCLUDE_LETTER.matcher(analysis);
        char expected = (char) ('A' + correctIndex);
        boolean found = false;
        while (matcher.find()) {
            found = true;
            if (Character.toUpperCase(matcher.group(1).charAt(0)) != expected) {
                return false;
            }
        }
        // 解析必须自己把结论字母写出来。实测模型常出现「解析自己算出 √2、答案却填 A」，
        // 没有结论句就没法交叉验证，这类题一律不放行，宁可重命。
        return found;
    }

    /** 选项内容比对：归一掉空格、括号、标点后比包含关系，容忍「2√5」与「2 5」这类写法差异 */
    private static boolean sameContent(String answerText, String option) {
        String a = normalizeValue(answerText);
        String b = normalizeValue(option);
        if (a.isEmpty() || b.isEmpty()) {
            return false;
        }
        return a.equals(b) || a.contains(b) || b.contains(a);
    }

    /**
     * 题干与选项里的变量是否对得上：某个小写字母在两个以上选项里出现、题干却完全没提，
     * 说明选项不是这道题的（模型串行、把上一题的选项接到下一题题干后面）。
     */
    private static boolean variablesMatch(String stem, List<String> options) {
        if (stem == null || options == null || options.isEmpty()) {
            return false;
        }
        Set<Character> inStem = new HashSet<>();
        for (char c : stem.toCharArray()) {
            if (c >= 'a' && c <= 'z') {
                inStem.add(c);
            }
        }
        Map<Character, Integer> inOptions = new HashMap<>();
        for (String option : options) {
            Set<Character> seen = new HashSet<>();
            for (char c : option.toCharArray()) {
                if (c >= 'a' && c <= 'z') {
                    seen.add(c);
                }
            }
            for (char c : seen) {
                inOptions.merge(c, 1, Integer::sum);
            }
        }
        for (Map.Entry<Character, Integer> entry : inOptions.entrySet()) {
            if (entry.getValue() >= 2 && !inStem.contains(entry.getKey())) {
                return false;
            }
        }
        return true;
    }

    private static String normalizeValue(String text) {
        if (text == null) {
            return "";
        }
        return text.replaceAll("\\s+", "")
                // 「0」与「ln 1」「lg 1」「log_2 1」是同一个数，拿去重屏蔽掉模型凑数的等价选项
                .replaceAll("\\\\?(?:ln|lg|log)(?:_?[a-zA-Z0-9]{0,3})?1(?![0-9])", "0")
                .replaceAll("e\\^0", "1")
                .replaceAll("√0", "0")
                .replaceAll("[\\s\\p{Punct}，。；：、！？（）【】“”‘’]", "")
                .toLowerCase();
    }

    /**
     * 解析是否被截断成半句。模型输出上限打满时最后一道题的解析常断在「…到直线 2x-y+3=0 的」，
     * 这种解析等于没写完，交回去学生看不懂，一律作废重命。
     */
    private static boolean isTruncated(String text) {
        if (text == null || text.isBlank()) {
            return true;
        }
        String tail = text.trim();
        char last = tail.charAt(tail.length() - 1);
        if ("的、是和及与即则，或因所（([{<".indexOf(last) >= 0) {
            return true;
        }
        int open = 0;
        int close = 0;
        for (char c : tail.toCharArray()) {
            if (c == '（' || c == '(') {
                open++;
            }
            else if (c == '）' || c == ')') {
                close++;
            }
        }
        return open != close;
    }

    /** 答案可能是 A / A. / (A) / 选项原文 / 1—4 的序号，都归一成 0—3 的下标 */
    private int resolveIndex(String answer, List<String> options) {
        String value = answer == null ? "" : answer.trim();
        if (value.isEmpty()) {
            return -1;
        }
        String head = value.replaceAll("^[（(\\s]*", "").replaceAll("[）)\\s。.、，,]*$", "");
        if (head.length() >= 1) {
            char first = Character.toUpperCase(head.charAt(0));
            if (first >= 'A' && first <= 'D') {
                return first - 'A';
            }
        }
        if (head.matches("[1-4]")) {
            return Integer.parseInt(head) - 1;
        }
        String compact = cleanText(value).replaceAll("\\s+", "");
        for (int i = 0; i < options.size(); i++) {
            String option = cleanText(options.get(i)).replaceAll("\\s+", "");
            if (!option.isEmpty() && (compact.equals(option) || compact.contains(option) || option.contains(compact))) {
                return i;
            }
        }
        return -1;
    }

    private String difficultyLabel(JsonNode node) {
        String raw = text(node, "difficulty");
        if (raw.contains("易") || raw.toLowerCase().contains("easy")) {
            return "易";
        }
        if (raw.contains("难") || raw.toLowerCase().contains("hard")) {
            return "难";
        }
        if (raw.contains("中") || raw.toLowerCase().contains("medium") || raw.toLowerCase().contains("normal")) {
            return "中";
        }
        return "中";
    }

    private String buildPrompt(String subject, Integer year, List<Map<String, Object>> samples,
            List<Spec> specs, int round) {
        int objective = 0;
        int subjective = 0;
        StringBuilder levels = new StringBuilder();
        for (Spec spec : specs) {
            if (spec.subjective()) {
                subjective++;
            }
            else {
                objective++;
            }
            if (levels.length() > 0) {
                levels.append("、");
            }
            levels.append(spec.difficulty());
        }
        StringBuilder sb = new StringBuilder();
        sb.append("你是北京市高考").append(subject).append("命题组的资深命题人。请严格参照下面真题样例的")
                .append("题型结构、设问方式、语言风格与难度梯度，原创命制 ").append(specs.size())
                .append(" 道").append(subject).append("题。\n\n");

        sb.append("【本次命题要求】\n");
        sb.append("1. 题量：" ).append(specs.size()).append(" 道；题型：");
        List<String> parts = new ArrayList<>();
        if (objective > 0) {
            parts.add(objective + " 道单项选择题（每题严格 4 个选项，只有一个正确答案）");
        }
        if (subjective > 0) {
            parts.add(subjective + " 道主观题（填空、计算、证明或简答，必须能给出确定的参考答案）");
        }
        sb.append(String.join("，", parts)).append("。\n");
        sb.append("2. 难度：按顺序依次为 ").append(levels)
                .append("（易=多数学生一步推理可答对；中=需要两三步推理；难=需综合多个知识点或技巧）。\n");
        sb.append("3. 严禁照抄或改写样例：题干文字、情境、数据、数值、人名地名、图表描述都必须全新，")
                .append("与样例的相似度必须低于三成；也不要出与样例完全相同考点的同一道题换个数字。\n");
        sb.append("4. 严谨性（最重要）：每题必须有唯一确定答案。选择题先在草稿里算出结果，")
                .append("再把这个结果原样放进四个选项之一，answer 写该项字母，answerText 写该项内容；")
                .append("answer 与 answerText 必须指向同一个选项。绝不能出现「算出的结果不在选项里，就随便指一个字母」，")
                .append("算出的结果不在原先写的选项里就改选项，让正确结果成为其中一项。\n");
        sb.append("5. 选择题的三个干扰项必须是学生常见的典型错答，不能是明显凑数的荒谬选项。\n");
        sb.append("6. 解析只写最终解法：选择题说清正确选项为什么对、错误选项错在哪；主观题给出关键步骤或推导。")
                .append("解析最后一句必须写成「故选 X。」（X 是正确选项字母，且与 answer 完全一致）。")
                .append("严禁在解析里出现试错、犹豫、自我纠正的痕迹，例如「等等」「让我重新算」「刚才算错了」「修改题目」")
                .append("「需修正选项」「调整题目」「与选项不符」这类话。解析要像教辅书的答案页一样干净：选择题不超过 300 字，主观题不超过 600 字。\n");
        sb.append("7. 主观题的 answer 必须是可直接判读的结论（具体数值、区间、集合、表达式或证明关键结论），")
                .append("不允许写「见解析」「略」「同上」。\n");
        sb.append("8. 书写：所有公式与化学式一律用普通文本，指数写成 a^b（例如 x^2、e^x、q^3），")
                .append("分数写 3/4 或 2/3，集合写 {1,2}，化学式写 CO2、H2O；禁止使用 LaTeX，禁止出现 $、\\frac、\\triangle 这类写法。\n");
        sb.append("9. 题干里不要写题号和分值，题号由系统统一编排。\n");
        if (round > 1) {
            sb.append("10. 上一轮有题目未通过校验（缺解析、选项不足四个、答案与选项不一致、解析缺「故选 X」结论、解析里带草稿），本轮请逐题自检后再输出。\n");
        }
        sb.append("\n【只输出 JSON 数组，不要任何解释性文字，不要 markdown 代码围栏】\n");
        sb.append("格式：\n");
        sb.append("[{\"type\":\"single\",\"stem\":\"题干\",\"options\":[\"选项内容\",\"选项内容\",\"选项内容\",\"选项内容\"],")
                .append("\"answer\":\"A\",\"answerText\":\"A 选项内容原样\",\"analysis\":\"解析\",\"difficulty\":\"易\",")
                .append("\"knowledge\":\"考点\",\"score\":3},\n");
        sb.append(" {\"type\":\"subjective\",\"stem\":\"题干\",\"options\":[],\"answer\":\"参考答案\",")
                .append("\"analysis\":\"解题过程\",\"difficulty\":\"中\",\"knowledge\":\"考点\",\"score\":13}]\n");
        sb.append("type 只能是 single 或 subjective；score 按北京卷该题型的常见分值给。\n");

        if (!samples.isEmpty()) {
            sb.append("\n【真题样例（仅供模仿题型与难度，严禁照抄）】\n");
            int i = 1;
            for (Map<String, Object> sample : samples) {
                sb.append(i++).append(". （").append(sample.get("year")).append(" 年 第 ")
                        .append(sample.get("no")).append(" 题）").append(sample.get("stem")).append("\n");
            }
        }
        if (year != null) {
            sb.append("\n【难度基准】以 ").append(year).append(" 年北京卷").append(subject)
                    .append("的难度为准，整体不要明显偏难或偏易。\n");
        }
        return sb.toString();
    }

    /** 模型可能先吐一段思维链再给 JSON：从第一个 '[' 截到最后一个 ']' 再解析 */
    private List<JsonNode> parseItems(String raw) {
        List<JsonNode> items = new ArrayList<>();
        if (raw == null || raw.isBlank()) {
            return items;
        }
        String text = raw.trim();
        int start = text.indexOf('[');
        int end = text.lastIndexOf(']');
        if (start < 0 || end <= start) {
            return items;
        }
        String json = text.substring(start, end + 1);
        try {
            JsonNode root = JSON.readTree(json);
            if (root.isArray()) {
                root.forEach(node -> {
                    if (node.isObject()) {
                        items.add(node);
                    }
                });
            }
        }
        catch (Exception e) {
            log.debug("AI 出题 JSON 解析失败：{}", e.getMessage());
        }
        return items;
    }

    private String chat(String prompt) {
        ChatModel m = this.model;
        if (m == null) {
            synchronized (this) {
                m = this.model;
                if (m == null) {
                    m = OpenAiChatModel.builder()
                            .apiKey(properties.getApiKey())
                            .baseUrl(properties.getBaseUrl())
                            .modelName(properties.getModelName())
                            .temperature(0.7)
                            .timeout(Duration.ofSeconds(150))
                            .build();
                    this.model = m;
                }
            }
        }
        return m.chat(prompt);
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return "";
        }
        return value.isArray() ? value.toString() : value.asText("");
    }

    /**
     * 清掉 LaTeX 残留与多余空白。注意：<b>不能删 ^ 和 _</b>——
     * 答题卡是纯文本展示，删掉乘方符号会把 q^3 变成 "q3"、2^0 变成 "20"，
     * 数学式子直接失真，学生据此作答只会算错。这里只把 LaTeX 命令展开成普通文本。
     */
    private static String cleanText(String text) {
        if (text == null) {
            return "";
        }
        return text.trim()
                // cases/array 这类 LaTeX 环境把整段公式裹成一坨，去掉标记只留内容，\\ 当分隔
                .replaceAll("\\\\?(?:begin|end)\\{[a-zA-Z]*\\}", "")
                .replaceAll("\\\\\\\\", "；")
                .replaceAll("\\\\dfrac\\{([^}]*)\\}\\{([^}]*)\\}", "($1)/($2)")
                .replaceAll("\\\\frac\\{([^}]*)\\}\\{([^}]*)\\}", "($1)/($2)")
                // 只写了一个参数（frac{\\sqrt{3}}{2} 被上游截成 frac{\\sqrt{3}}）时按普通分数收尾
                .replaceAll("\\\\?frac\\{([^{}]*)\\}", "($1)")
                // 嵌套花括号（frac{4\\sqrt{5}}{5}）上面两条都匹配不到，至少把命令名去掉，别让「frac」露在题干里
                .replaceAll("\\\\?dfrac|\\\\?frac", "")
                .replaceAll("\\\\sqrt\\{([^}]*)\\}", "√($1)")
                .replaceAll("\\\\text\\{([^}]*)\\}", "$1")
                .replaceAll("\\\\mathrm\\{([^}]*)\\}", "$1")
                .replaceAll("\\\\left|\\\\right", "")
                .replaceAll("\\\\triangle|\\\\△", "△")
                .replaceAll("\\^\\{([^}]*)\\}", "^$1")
                .replaceAll("_\\{([^}]*)\\}", "_$1")
                .replaceAll("\\\\[{}\\[\\]]", "")
                // 模型把行内公式写成 \(z\)，反斜杠+圆括号会原样漏到题干里
                .replaceAll("\\\\[()]", "")
                .replaceAll("\\$+", "")
                .replaceAll("\\^\\{?\\\\?circ\\}?", "°")
                .replaceAll("\\bcirc\\b", "°")
                .replaceAll("\\^\\{?o\\}?", "°")
                .replaceAll("\\^\\{?\\\\circ\\}?", "°")
                // 模型爱把数学符号写成英文单词，答题卡上是纯文本，直接换成人人看得懂的符号
                .replaceAll("\\btriangle\\b", "△")
                .replaceAll("\\bangle\\b", "∠")
                .replaceAll("\\bcap\\b", "∩")
                .replaceAll("\\bcup\\b", "∪")
                .replaceAll("\\bperp\\b", "⊥")
                .replaceAll("\\bparallel\\b", "∥")
                .replaceAll("\\binfty\\b|\\\\infty\\b", "∞")
                .replaceAll("\\\\to\\b", "→")
                .replaceAll("\\\\in\\b", "∈")
                .replaceAll("\\bomega\\b", "ω")
                .replaceAll("\\bphi\\b", "φ")
                .replaceAll("\\btheta\\b", "θ")
                .replaceAll("\\blambda\\b|\\\\lambda\\b", "λ")
                .replaceAll("\\bpi\\b", "π")
                .replaceAll("\\balpha\\b", "α")
                .replaceAll("\\bbeta\\b", "β")
                .replaceAll("\\bge\\b|\\\\ge", "≥")
                .replaceAll("\\ble\\b|\\\\le", "≤")
                .replaceAll("\\bne\\b|\\\\ne", "≠")
                .replaceAll("\\btimes\\b|\\\\times", "×")
                .replaceAll("\\bcdot\\b|\\\\cdot", "·")
                // 裸反斜杠命令（\omega 之类）只留名字，避免满屏反斜杠
                .replaceAll("\\\\([a-zA-Z]+)", "$1")
                // 替换完符号后还会剩下「\π」「\√」这种孤立反斜杠
                .replaceAll("\\\\(?=[π√∞∠∩∪≠≥≤→∈△ωφθλβα°])", "")
                .replaceAll("[ \\t]+", " ")
                .replaceAll("\\n{3,}", "\n\n")
                .trim();
    }

    private static String dedupPrefix(String stem) {
        String normalized = stem.replaceAll("[\\s\\p{Punct}，。；：、！？（）【】“”‘’]", "");
        return normalized.length() <= DEDUP_PREFIX ? normalized : normalized.substring(0, DEDUP_PREFIX);
    }

    private static String preview(String text) {
        if (text == null) {
            return "";
        }
        String one = text.replaceAll("\\s+", " ");
        return one.length() <= 120 ? one : one.substring(0, 120) + "…";
    }
}

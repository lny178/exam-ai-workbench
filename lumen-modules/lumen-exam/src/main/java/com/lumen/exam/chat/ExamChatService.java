package com.lumen.exam.chat;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.query.Query;
import lombok.extern.slf4j.Slf4j;
import com.lumen.exam.ai.rag.BeijingExamKeywordContentRetriever;
import com.lumen.exam.crawler.CrawlerArticle;
import com.lumen.exam.crawler.CrawlerClient;
import com.lumen.exam.knowledge.ExamKnowledgeIndex;
import com.lumen.exam.service.PaperFileService;
import com.lumen.exam.service.PaperFileService.PaperLink;
import com.lumen.exam.service.PaperPageService;
import com.lumen.exam.service.QuestionCard;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * 高考真题对话编排服务（对应原项目 AiController 的三类卡片分支 + 流式解析，出口改为事件回调）。
 *
 * <p>与平台的结合方式：
 * <ul>
 *   <li>题卡（question）、试卷 PDF（paper）事件协议与原来保持一致，前端可直接复用解析逻辑；</li>
 *   <li>检索完全复用原有「确定性优先 + 中文向量兜底」混合检索器；</li>
 *   <li>模型流式调用通过 {@link AnswerStreamer} 抽象，不注册平台级 bean，无 LangChain4j starter 冲突。</li>
 * </ul>
 *
 * <p>会话与成本治理（本类承担的三条业务约束）：
 * <ol>
 *   <li>会话记忆按「访问者标识 + 会话ID」隔离：该模块对外免登录开放，若只按 sessionId 存记忆，
 *       任意两个访客不传 sessionId 就会共用 "default" 上下文，出现串话；</li>
 *   <li>记忆存 Redis（不可用时降级为进程内缓存），重启不丢、多实例可共享；过期时间可配，默认不按时间过期，
 *       由 10000 个会话的容量上限按最久未使用淘汰兜底；</li>
 *   <li>题库未命中且问题明显指向具体真题时，直接给出"未收录"的确定性答复，不调用模型，
 *       从流程上消除"没有依据也编一段解析"的幻觉；同时对模型并发做全局限流，避免匿名请求打满额度。</li>
 * </ol>
 */
@Slf4j
@Service
public class ExamChatService {


    /** 明显指向"某年某科某题"的问法：命中且题库无资料时直接拒答，避免编造 */
    private static final Pattern SPECIFIC_EXAM_QUESTION = Pattern.compile(
        "(19|20)\\d{2}\\s*年?|北京卷|高考|真题|第\\s*\\d+\\s*题|答案|解析");

    /** 政策类问法：报名、志愿、录取、分数线这些信息只在考试院官网通知里，真题库必然检不到 */
    private static final Pattern POLICY_QUESTION = Pattern.compile(
        "报名|志愿|录取|分数线|投档|提档|批次|征集|调剂|退档|招生|体检|加分|"
            + "选科|赋分|一分一段|位次|强基|专项计划|艺术类|体育类|外语口试|口语考试|"
            + "学籍|户籍|复读|往届|应届|考试安排|考试时间|政策");

    /**
     * 全文检索分数的强弱分界（MySQL ngram 模式下的相关度值）。
     * 具体事项（「2026 北京高考报名时间」）能到 10 分以上；
     * 泛泛一句「今年高考政策是？」只有 3 分上下，排第一的常是不相干的招生公告。
     * 低于这条线就改用「最近发布的政策文件」，让模型按时间维度归纳。
     */
    private static final double POLICY_WEAK_SCORE = 5.0;

    /** 泛政策问题最多喂几篇给模型 */
    private static final int POLICY_LATEST_LIMIT = 5;

    /** SSE 事件出口：eventName 为 null 表示默认消息事件（token 流） */
    public interface EventSink {
        void onEvent(String eventName, String data);

        void onComplete();

        void onError(Throwable error);
    }

    private final ExamKnowledgeIndex knowledgeIndex;
    private final PaperFileService paperFileService;
    private final PaperPageService paperPageService;
    private final ExamWritingResolver writingResolver;
    private final ObjectMapper objectMapper;
    private final AnswerStreamer answerStreamer;
    private final ExamChatProperties properties;

    /** 会话记忆（Redis 主存储 + 进程内兜底），键 = 访问者标识 + 会话ID */
    private final ExamChatMemory memory;

    /** 政策文章检索：题库答不了的「报名时间 / 考试安排」类问题走这里，数据来自每日抓取的官网通知 */
    private final CrawlerClient crawlerClient;

    /** 全局模型并发闸门：匿名流量下防止把上游额度与本地线程同时打满 */
    private final Semaphore modelSlots;

    private final String systemPrompt;

    public ExamChatService(ExamKnowledgeIndex knowledgeIndex,
                           PaperFileService paperFileService,
                           PaperPageService paperPageService,
                           ExamWritingResolver writingResolver,
                           ObjectMapper objectMapper,
                           AnswerStreamer answerStreamer,
                           ExamChatProperties properties,
                           ExamChatMemory memory,
                           CrawlerClient crawlerClient) {
        this.knowledgeIndex = knowledgeIndex;
        this.paperFileService = paperFileService;
        this.paperPageService = paperPageService;
        this.writingResolver = writingResolver;
        this.objectMapper = objectMapper;
        this.answerStreamer = answerStreamer;
        this.properties = properties;
        this.memory = memory;
        this.crawlerClient = crawlerClient;
        int maxConcurrent = Math.max(1, properties.getMaxConcurrentCalls());
        this.modelSlots = new Semaphore(maxConcurrent, true);
        this.systemPrompt = loadSystemPrompt();
    }

    /**
     * 同步发起对话：普通文本 token 以 JSON 字符串包装推送（防止英文空格被 SSE 吞掉）
     *
     * @param clientKey 访问者标识（登录用户 ID，或匿名访客的 IP+UA 摘要），用于会话记忆隔离
     */
    public void chat(String clientKey, String sessionId, String message, EventSink sink) {
        String sid = (sessionId == null || sessionId.isBlank()) ? "default" : sessionId;
        String key = cacheKey(clientKey, sid);
        String input = message == null ? "" : message.trim();
        if (input.isEmpty()) {
            emitTokens(List.of("请告诉我你想看哪一年、哪一科的题目，例如「2025 北京数学第 7 题」。"), sink);
            return;
        }
        try {
            // 1. 索要试卷 PDF：直接推 paper 卡片事件，不让大模型把整卷公式吐到聊天框
            List<PaperLink> papers = paperFileService.resolve(input);
            if (papers.size() > PaperFileService.MAX_CARDS_PER_ASK) {
                String overLimitInput = input
                        + "\n（系统提示：用户这次一次要了 " + papers.size() + " 套试卷，超过单次 5 套的展示上限。"
                        + "本次不要列出任何试卷清单、科目表或题目，也不要说「系统」「限制」「规则」这类字眼；"
                        + "只需用 1—2 句亲切自然的话回应：为了让您看得更清楚，一次最多先给您 5 套试卷，"
                        + "建议按年份或科目分批来取（比如先说某一年的某一科），并顺势问一句想先看哪几套。）";
                streamWithRag(key, overLimitInput, false, sink);
                return;
            }
            if (!papers.isEmpty()) {
                String intro = buildPaperIntro(papers);
                sink.onEvent("paper", objectMapper.writeValueAsString(papers));
                emitTokens(List.of(intro), sink);
                return;
            }
            // 1.5 写作题（英语作文/书面表达）：题型级原卷区段定位，补齐早期年份无题号作文被按题切片漏掉的问题
            String writingContext = writingResolver.resolve(input);
            if (writingContext != null) {
                QuestionCard writingCard = QuestionCard.parse(writingContext);
                if (writingCard != null) {
                    paperPageService.enrich(writingCard);
                    sink.onEvent("question", objectMapper.writeValueAsString(writingCard));
                    String writingInput = input
                            + "\n（系统提示：原卷写作题原文已通过题卡展示，请直接按开放题/写作题要求给出 2—4 句写作要点与思路，"
                            + "若检索原文附有范文则点评其结构与要点；不要复述题干，不要说「题库」「切分」「未收录」等字样。）";
                    List<ChatMessage> messages = new ArrayList<>();
                    messages.add(SystemMessage.from(systemPrompt));
                    messages.add(UserMessage.from(writingInput + "\n\n" + writingContext));
                    runStreamer(key, messages, null, sink);
                    return;
                }
            }
            if (paperFileService.isPaperAsk(input)) {
                String clarifyInput = input
                        + "\n（系统提示：用户想找试卷或真题，但这次没有匹配到可直接展示的 PDF。请像一位耐心的老师那样自然回应："
                        + "信息不明确就用一句友好自然的话反问想看哪一年、哪一科（可顺带提一句收录 2017—2026 年北京卷，"
                        + "像「2025 北京数学」这样问最快）；若年份科目明确但未收录，就如实说明并给出可选范围。"
                        + "不要列虚假的试卷清单，也不要复述题干。）";
                streamWithRag(key, clarifyInput, false, sink);
                return;
            }

            // 2. 精确单题：先推 question 题卡事件，模型只写解析（同时把该题检索原文带给模型作为依据）
            QuestionCard card = null;
            String cardSourceText = null;
            if (BeijingExamKeywordContentRetriever.extractQuestionNo(input) != null) {
                List<Content> hits = retrieveQuietly(input);
                if (!hits.isEmpty()) {
                    card = QuestionCard.parse(hits.get(0).textSegment().text());
                    if (card != null) {
                        cardSourceText = hits.get(0).textSegment().text();
                    }
                }
            }
            if (card != null) {
                paperPageService.enrich(card);
                sink.onEvent("question", objectMapper.writeValueAsString(card));
                String answerInput = input
                        + "\n（系统提示：本题题卡已展示出处、完整原文、选项与答案，回复只需 2—3 句解析，"
                        + "以「解析：」开头；解析第一句先点明题目依据的那一句原文（完形填空/语篇填空写出第 "
                        + card.getNo() + " 空所在的英文原句）；"
                        + "不要自创标题，不要重复题干、选项或答案，不要列排除项，不要出现「说明」「题库」「收录」「核对」「切分」等字样。"
                        + ("SOURCE_TEXT_ONLY".equals(card.getFigureStatus())
                            ? "原卷为网页整理的纯文本版、未收录配图，解析时不要凭空描述图形细节。" : "")
                        + "）";
                List<ChatMessage> messages = new ArrayList<>();
                messages.add(SystemMessage.from(systemPrompt));
                messages.add(UserMessage.from(answerInput + "\n\n" + cardSourceText));
                runStreamer(key, messages, null, sink);
                return;
            }

            // 3. 普通提问：走混合检索 + RAG 上下文 + 会话记忆
            streamWithRag(key, input, true, sink);
        } catch (Exception e) {
            sink.onError(e);
        }
    }

    /** 最新政策排在检索命中前面，按 id 去重，最多留 {@link #POLICY_LATEST_LIMIT} 篇给模型 */
    private static List<CrawlerArticle> mergePolicyArticles(List<CrawlerArticle> latest,
                                                            List<CrawlerArticle> hits) {
        Map<Long, CrawlerArticle> merged = new LinkedHashMap<>();
        for (CrawlerArticle article : latest) {
            merged.putIfAbsent(article.id(), article);
        }
        for (CrawlerArticle article : hits) {
            merged.putIfAbsent(article.id(), article);
        }
        return merged.values().stream().limit(POLICY_LATEST_LIMIT).toList();
    }

    /**
     * 把官网原文和作答要求拼成一条用户消息。
     *
     * @param broad true 表示用户问的是整体政策（没有具体事项），要模型先归纳近期重点
     */
    private static String policyPromptOf(String input, List<CrawlerArticle> policies, boolean broad) {
        StringBuilder prompt = new StringBuilder(input)
                .append("\n\n（只输出最终答复。不要复述下面的提示内容，不要写「用户问的是」「检索到的文件」「策略如下」"
                        + "「回答结构」这类分析过程，第一句话就是给用户看的结论。）\n\n【官网政策原文】\n");
        for (CrawlerArticle article : policies) {
            prompt.append("《").append(article.title()).append("》");
            if (article.publishDate() != null && !article.publishDate().isBlank()) {
                prompt.append("（").append(article.publishDate()).append(" 发布）");
            }
            prompt.append("\n").append(article.excerpt()).append("\n\n");
        }
        prompt.append("（系统提示：当前日期是 ").append(LocalDate.now()).append("。")
                .append("以上是北京教育考试院 / 北京市教育委员会官网的通知原文，"
                        + "用户问的是政策类问题，不是某道具体题目。请依据这些官方文件直接作答，"
                        + "引用时点明文件标题和发布日期，文件里没写的时间、条件、流程一律不要编。");
        if (broad) {
            prompt.append("用户问的是整体政策方向，不是某个具体事项：请先概括这批文件反映的近期重点"
                    + "（如报名与考试安排、录取批次、照顾政策），再点出 2—3 条关键时间或条件，"
                    + "每条都用「文件标题 + 发布日期」标明出处；不要把某一份文件的内容当成全部政策。");
            prompt.append("另外注意年份对应关系：官网在高考前一年秋天发布的文件是面向下一届考生的，"
                    + "标题里的年份指他们参加高考的那一年。如果文件对应的是下一届、而用户口中的「今年」指刚考完的那一届，"
                    + "要先用一句话说明这个差别，再回答，不要把两届混在一起。");
        }
        prompt.append("如果这些文件没有覆盖用户问的点，就如实说明「官网近期通知里没查到这一条」，"
                + "并建议以官网公布为准。）");
        return prompt.toString();
    }

    private void streamWithRag(String key, String input, boolean withHistory, EventSink sink) {
        // 政策类问题优先查官网通知。真题库只收试卷和题目，问「报名时间」「录取批次」这类
        // 必然检不到准确信息；即使题库因为「北京」「高考」等词误命中真题片段，也不能拿不相关
        // 的真题凑答案，先让考试院官网原文说话，查不到再回落到普通流程。
        // 放在题库检索之前还有一个原因：政策问题不需要跑一遍真题检索，省掉那 1 秒左右。
        if (properties.isRequireEvidence() && POLICY_QUESTION.matcher(input).find()) {
            List<CrawlerArticle> policies = crawlerClient.search(input, 3);
            // 泛泛一句「今年高考政策是」在 ngram 下只有 3 分左右，排第一的常是不相干的招生公告；
            // 这种问句改成按发布时间取最近的政策文件，让模型按时间线归纳近期重点。
            boolean broad = policies.stream().mapToDouble(CrawlerArticle::score).max().orElse(0D)
                    < POLICY_WEAK_SCORE;
            if (broad) {
                List<CrawlerArticle> latest = crawlerClient.latest(POLICY_LATEST_LIMIT);
                if (!latest.isEmpty()) {
                    policies = mergePolicyArticles(latest, policies);
                }
            }
            if (!policies.isEmpty()) {
                List<ChatMessage> messages = new ArrayList<>();
                messages.add(SystemMessage.from(systemPrompt));
                if (withHistory) {
                    messages.addAll(snapshotHistory(key));
                }
                messages.add(UserMessage.from(policyPromptOf(input, policies, broad)));
                runStreamer(key, messages, UserMessage.from(input), sink);
                return;
            }
        }

        List<Content> hits = retrieveQuietly(input);

        // 明确指向"某年某科某题"、题库和政策库都没有依据时直接拒答，避免编造。
        if (hits.isEmpty() && properties.isRequireEvidence() && SPECIFIC_EXAM_QUESTION.matcher(input).find()) {
            List<CrawlerArticle> policies = crawlerClient.search(input, 3);
            if (!policies.isEmpty()) {
                List<ChatMessage> messages = new ArrayList<>();
                messages.add(SystemMessage.from(systemPrompt));
                if (withHistory) {
                    messages.addAll(snapshotHistory(key));
                }
                messages.add(UserMessage.from(policyPromptOf(input, policies, false)));
                runStreamer(key, messages, UserMessage.from(input), sink);
                return;
            }
            emitTokens(List.of("这个问题在题库和官网通知里都没检索到依据，为了避免给你错误信息，我先不作答。"
                + "题库收录了 2017—2026 年北京卷真题；问具体题目可以换成「2025 北京数学第 7 题」这样的说法，"
                + "问政策可以换成「北京高考报名时间」这样的说法再试一次。"), sink);
            return;
        }

        StringBuilder userText = new StringBuilder(input);
        if (!hits.isEmpty()) {
            userText.append("\n\n【检索到的知识库资料】\n");
            for (Content c : hits) {
                userText.append(c.textSegment().text()).append("\n\n");
            }
        } else {
            userText.append("\n（系统提示：题库未检索到与本次提问相关的原卷内容。若无法确定答案，请直接说明「资料中未收录」，"
                + "不要编造年份、题号、答案或出处。）");
        }
        List<ChatMessage> history = withHistory ? snapshotHistory(key) : List.of();
        List<ChatMessage> messages = new ArrayList<>();
        messages.add(SystemMessage.from(systemPrompt));
        messages.addAll(history);
        messages.add(UserMessage.from(userText.toString()));
        runStreamer(key, messages, UserMessage.from(input), sink);
    }

    private void runStreamer(String key, List<ChatMessage> messages, UserMessage historyUserMsg, EventSink sink) {
        // 全局限流：并发打满时快速失败并给出可理解提示，避免请求排队堆积
        boolean acquired;
        try {
            acquired = modelSlots.tryAcquire(properties.getQueueWaitSeconds(), TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            acquired = false;
        }
        if (!acquired) {
            emitTokens(List.of("现在同时提问的人有点多，请稍等几秒再发一次。"), sink);
            return;
        }
        AtomicBoolean released = new AtomicBoolean(false);
        StringBuilder fullAnswer = new StringBuilder();
        answerStreamer.stream(messages, new AnswerStreamer.Callback() {
            @Override
            public void onToken(String token) {
                fullAnswer.append(token);
                sink.onEvent(null, jsonString(token));
            }

            @Override
            public void onComplete() {
                try {
                    if (historyUserMsg != null && fullAnswer.length() > 0) {
                        appendHistory(key, historyUserMsg, AiMessage.from(fullAnswer.toString()));
                    }
                    sink.onComplete();
                } finally {
                    release(released);
                }
            }

            @Override
            public void onError(Throwable error) {
                try {
                    log.warn("[ExamChat] 本次问答失败: {}", error.toString());
                    if (fullAnswer.length() > 0) {
                        // 已经输出过一部分内容：补一句说明后正常收尾，别让前端把整段回答当成失败丢掉
                        sink.onEvent(null, jsonString("\n\n（回答中断：模型服务连接被重置，可以点「重试」重新生成。）"));
                        sink.onComplete();
                        return;
                    }
                    sink.onError(new IllegalStateException(friendlyModelError(error), error));
                } finally {
                    release(released);
                }
            }
        });
    }

    private void release(AtomicBoolean released) {
        if (released.compareAndSet(false, true)) {
            modelSlots.release();
        }
    }

    /** 把底层网络异常翻译成用户能看懂的一句话，原始堆栈只打日志 */
    private static String friendlyModelError(Throwable error) {
        Throwable root = error;
        int guard = 0;
        while (root.getCause() != null && root.getCause() != root && guard++ < 8) {
            root = root.getCause();
        }
        String raw = root.getMessage() == null ? "" : root.getMessage();
        String lower = raw.toLowerCase();
        if (root instanceof java.net.SocketException
                || lower.contains("connection reset")
                || lower.contains("socket")) {
            return "模型服务连接被重置（免费额度接口偶发断连），请点「重试」再发一次。";
        }
        if (root instanceof java.io.InterruptedIOException || lower.contains("timeout")) {
            return "模型服务响应超时，请点「重试」再发一次。";
        }
        return raw.isBlank() ? "模型服务暂时不可用，请稍后重试。" : raw;
    }

    private void emitTokens(List<String> chunks, EventSink sink) {
        for (String c : chunks) {
            sink.onEvent(null, jsonString(c));
        }
        sink.onComplete();
    }

    private List<Content> retrieveQuietly(String query) {
        try {
            List<Content> out = knowledgeIndex.retriever().retrieve(Query.from(query));
            return out == null ? List.of() : out;
        } catch (Throwable t) {
            // 检索组件故障（含本地嵌入模型加载失败抛出的 Error）只静默降级为无依据，
            // 不能让 NoClassDefFoundError/ExceptionInInitializerError 逃逸成整个对话请求的 500
            log.warn("[ExamChat] 检索失败，本次按「无依据」处理: {}", t.toString());
            return List.of();
        }
    }

    private List<ChatMessage> snapshotHistory(String key) {
        return memory.snapshot(key);
    }

    private void appendHistory(String key, UserMessage u, AiMessage a) {
        memory.append(key, u, a);
    }

    /**
     * 会话记忆的隔离键：访问者标识 + 会话ID。长度做截断，避免异常输入撑大 key。
     */
    private static String cacheKey(String clientKey, String sid) {
        String ck = clientKey == null || clientKey.isBlank() ? "anon" : clientKey;
        if (ck.length() > 64) {
            ck = ck.substring(0, 64);
        }
        String s = sid == null || sid.isBlank() ? "default" : sid;
        if (s.length() > 64) {
            s = s.substring(0, 64);
        }
        return ck + '|' + s;
    }

    private static String loadSystemPrompt() {
        try {
            return new String(new ClassPathResource("system-prompt.txt").getInputStream().readAllBytes(),
                    StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "你是北京高考真题学习助手，依据提供的真题资料准确作答，答案标注出处，未收录不编造。";
        }
    }

    private String jsonString(String text) {
        String value = text == null ? "" : text;
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            return "\"\"";
        }
    }

    private String buildPaperIntro(List<PaperLink> papers) {
        PaperLink first = papers.get(0);
        if (papers.size() == 1) {
            return "已找到 **" + first.year() + " 年北京卷 " + first.subject()
                    + "** 高考真题与参考答案 PDF，点击下方卡片即可预览或下载。";
        }
        long yearCount = papers.stream().map(PaperLink::year).distinct().count();
        if (yearCount == 1) {
            return "已找到 **" + first.year() + " 年北京卷** 共 " + papers.size()
                    + " 科的试卷 PDF（含参考答案），点击下方卡片可逐一预览或下载。";
        }
        return "已找到 **" + yearCount + " 个年份共 " + papers.size()
                + " 套北京卷试卷 PDF（含参考答案）**，点击下方卡片可逐一预览或下载。";
    }
}

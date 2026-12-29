package com.lumen.exam.knowledge;

import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.embedding.onnx.bgesmallzhv15q.BgeSmallZhV15QuantizedEmbeddingModel;
import com.lumen.exam.ai.rag.BeijingExamHybridContentRetriever;
import com.lumen.exam.ai.rag.BeijingExamKeywordContentRetriever;
import com.lumen.exam.ai.rag.BeijingExamSemanticIndex;
import com.lumen.exam.ai.rag.ExamQuestionSplitter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 模块内的检索索引持有者：把「题库文本来源」与「检索/切片/向量实现」解耦。
 *
 * <p>只换水源、不换水管：
 * <ul>
 *   <li>{@code exam.question-source=mysql}（默认）：从 MySQL 读出文本拼回后，交给原有关键词检索器、
 *       原有按题切片器与原向量模型处理；</li>
 *   <li>{@code exam.question-source=md}：从内置 md 文本读取，走同一套处理逻辑（一键回退开关）；</li>
 *   <li>MySQL 里还没有导入数据时自动回退内置 md 并记日志，保证系统不会出现「有库无题」。 </li>
 * </ul>
 *
 * <p>采用懒加载：不在平台启动阶段计算 2000+ 题向量，避免拖慢平台启动；首次检索请求或调用
 * {@link #reload()} 时初始化，之后常驻内存。后台改题/重新导入后调 {@link #reload()} 即可刷新。
 */
@Component
public class ExamKnowledgeIndex {

    private static final double MIN_SEMANTIC_SCORE = 0.56;

    private final ExamPaperTextSource.MySql mysqlSource;
    private final ExamPaperTextSource.ClasspathMd mdSource;
    private final String configuredSource;
    private final Path vectorCacheFile;

    private final AtomicReference<State> current = new AtomicReference<>();

    public ExamKnowledgeIndex(ExamPaperTextSource.MySql mysqlSource,
                              ExamPaperTextSource.ClasspathMd mdSource,
                              @Value("${exam.question-source:mysql}") String configuredSource,
                              @Value("${exam.vector-cache:${java.io.tmpdir}/exam-question-vectors-ruoyi.bin}") String vectorCache) {
        this.mysqlSource = mysqlSource;
        this.mdSource = mdSource;
        this.configuredSource = configuredSource;
        this.vectorCacheFile = Path.of(vectorCache);
    }

    public BeijingExamHybridContentRetriever retriever() {
        State s = current.get();
        if (s == null) {
            synchronized (this) {
                s = current.get();
                if (s == null) {
                    s = buildState();
                    current.set(s);
                }
            }
        }
        return s.retriever;
    }

    /** 重新加载题库文本与检索索引（导入题库或后台改题后调用） */
    public synchronized void reload() {
        current.set(buildState());
    }

    /**
     * 取指定试卷的完整原文（如 2022_北京_英语.md）。
     * 优先使用内置原始 md：MySQL 拼回按行区间组装，早期无题号的书面表达段落可能不在题号区间内；
     * 这里只用于写作题等题型级抽取，不改变原有按题切分与检索口径。
     */
    public String paperText(String fileName) {
        String raw = mdSource.loadTexts().get(fileName);
        if (raw != null && !raw.isBlank()) {
            return raw;
        }
        State s = current.get();
        return s == null ? null : s.texts.get(fileName);
    }

    public Status status() {
        State s = current.get();
        if (s == null) {
            return new Status(configuredSource, "not-loaded", 0, 0);
        }
        return new Status(configuredSource, s.sourceDescription, s.paperCount, s.questionCount);
    }

    public record Status(String configuredSource, String activeSource, int paperCount, int semanticQuestionCount) {
    }

    private record State(BeijingExamHybridContentRetriever retriever, String sourceDescription,
                         int paperCount, int questionCount, Map<String, String> texts) {
    }

    private State buildState() {
        Map<String, String> texts;
        String sourceDesc;
        boolean mysqlMode = !"md".equalsIgnoreCase(configuredSource);
        Map<String, String> fromDb = mysqlMode ? mysqlSource.loadTexts() : Map.of();
        if (mysqlMode && !fromDb.isEmpty()) {
            texts = fromDb;
            sourceDesc = "mysql";
        } else {
            texts = mdSource.loadTexts();
            sourceDesc = mysqlMode ? "md-fallback(mysql-empty)" : "md";
        }
        // 与原文件模式完全相同的解析、滑窗与按题切片口径
        BeijingExamKeywordContentRetriever keyword = new BeijingExamKeywordContentRetriever(texts);
        List<ExamQuestionSplitter.ExamQuestion> split = new ExamQuestionSplitter().split(texts);
        String signature = "ruoyi-" + sourceDesc + ":" + texts.size() + ":"
                + ExamPaperArchiveSplitter.sha256(joinDigests(texts));
        EmbeddingModel model = new BgeSmallZhV15QuantizedEmbeddingModel();
        BeijingExamSemanticIndex semantic = new BeijingExamSemanticIndex(split, signature, model, vectorCacheFile);
        BeijingExamHybridContentRetriever retriever =
                new BeijingExamHybridContentRetriever(keyword, semantic, MIN_SEMANTIC_SCORE);
        long paperCount = texts.keySet().stream().filter(n -> n.matches("20\\d{2}_北京_.*\\.md")).count();
        System.out.println("[ExamKnowledgeIndex] 检索索引就绪 source=" + sourceDesc
                + ", docs=" + paperCount + ", semanticQuestions=" + semantic.questionCount());
        return new State(retriever, sourceDesc, (int) paperCount, semantic.questionCount(), texts);
    }

    private static String joinDigests(Map<String, String> texts) {
        List<String> names = new ArrayList<>(texts.keySet());
        names.sort(String::compareTo);
        StringBuilder sb = new StringBuilder();
        for (String name : names) {
            sb.append(name).append('=').append(ExamPaperArchiveSplitter.sha256(texts.get(name))).append('\n');
        }
        return sb.toString();
    }
}

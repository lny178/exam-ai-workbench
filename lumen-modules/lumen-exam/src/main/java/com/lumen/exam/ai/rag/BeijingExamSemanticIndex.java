package com.lumen.exam.ai.rag;

import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.embedding.onnx.bgesmallzhv15q.BgeSmallZhV15QuantizedEmbeddingModel;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * 单题级中文语义索引：BGE-small-zh-v1.5 本地 ONNX 向量 + 余弦相似度。
 *
 * <p>零 API Key、零费用、完全离线。首次启动按题切片并计算向量，之后缓存到
 * {@code target/exam-question-vectors.bin}，题库文件未变化时直接加载，秒级启动。
 * 查询时只做「按题意找题」，年份/科目/题号等精确条件仍由确定性检索器硬过滤。
 */
public class BeijingExamSemanticIndex {

    private static final int EMBED_BATCH_SIZE = 64;
    /** 切片/语义文本口径变化时递增，触发重新计算单题向量 */
    private static final int CACHE_VERSION = 14;
    private static final String CACHE_FILE = "exam-question-vectors.bin";

    private final EmbeddingModel embeddingModel;
    private final List<IndexedQuestion> questions;

    public BeijingExamSemanticIndex(Path docsDir) {
        this(docsDir, new BgeSmallZhV15QuantizedEmbeddingModel(), Path.of("target").resolve(CACHE_FILE));
    }

    public BeijingExamSemanticIndex(Path docsDir, EmbeddingModel embeddingModel, Path cacheFile) {
        this.embeddingModel = embeddingModel;
        this.questions = loadOrBuild(new ExamQuestionSplitter().split(docsDir), docSignature(docsDir), cacheFile);
    }

    /** 供 MySQL 题库模式使用：传入已切好的单题列表与题库内容签名（签名随题库内容变化而失效） */
    public BeijingExamSemanticIndex(List<ExamQuestionSplitter.ExamQuestion> split, String signature,
                                    EmbeddingModel embeddingModel, Path cacheFile) {
        this.embeddingModel = embeddingModel;
        this.questions = loadOrBuild(split, signature, cacheFile);
    }

    private List<IndexedQuestion> loadOrBuild(List<ExamQuestionSplitter.ExamQuestion> split,
                                              String signature, Path cacheFile) {
        List<IndexedQuestion> cached = loadCache(cacheFile, signature);
        if (cached != null) {
            System.out.println("[SemanticRAG] 已加载单题向量缓存: " + cached.size() + " 题");
            return cached;
        }
        List<IndexedQuestion> built = embedAll(split);
        saveCache(cacheFile, signature, built);
        System.out.println("[SemanticRAG] 已构建单题中文向量索引: " + built.size() + " 题");
        return built;
    }

    /** 按语义相似度召回单题；years/subjects 为空表示不限 */
    public List<Hit> search(String query, Set<Integer> years, Set<String> subjects, int topK, double minScore) {
        String cleaned = normalizeQuery(query);
        if (cleaned.isEmpty() || questions.isEmpty()) {
            return List.of();
        }
        float[] qv = embeddingModel.embed(cleaned).content().vector();
        List<Hit> hits = new ArrayList<>();
        for (IndexedQuestion item : questions) {
            if (!years.isEmpty() && !years.contains(Integer.parseInt(item.question.year()))) {
                continue;
            }
            if (!subjects.isEmpty() && !BeijingExamKeywordContentRetriever.matchesSubject(item.question.subject(), subjects)) {
                continue;
            }
            double score = cosine(qv, item.vector);
            if (score >= minScore) {
                hits.add(new Hit(item.question, score));
            }
        }
        hits.sort(Comparator.comparingDouble((Hit h) -> h.score).reversed());
        return hits.size() <= topK ? hits : hits.subList(0, topK);
    }

    public int questionCount() {
        return questions.size();
    }

    private List<IndexedQuestion> embedAll(List<ExamQuestionSplitter.ExamQuestion> split) {
        List<IndexedQuestion> out = new ArrayList<>(split.size());
        for (int from = 0; from < split.size(); from += EMBED_BATCH_SIZE) {
            int to = Math.min(split.size(), from + EMBED_BATCH_SIZE);
            List<dev.langchain4j.data.segment.TextSegment> texts = new ArrayList<>(to - from);
            for (int i = from; i < to; i++) {
                texts.add(dev.langchain4j.data.segment.TextSegment.from(split.get(i).semanticText()));
            }
            List<float[]> vectors = embeddingModel.embedAll(texts).content().stream()
                    .map(e -> e.vector()).toList();
            for (int i = from; i < to; i++) {
                out.add(new IndexedQuestion(split.get(i), vectors.get(i - from)));
            }
            if (from % 512 == 0 || to == split.size()) {
                System.out.println("[SemanticRAG] 向量化进度 " + to + "/" + split.size());
            }
        }
        return out;
    }

    /** 去掉问法噪声，保留实质题意；BGE 对短问句直接编码即可，无需额外指令前缀 */
    private static String normalizeQuery(String q) {
        String s = q.replaceAll("[\\s，。？！、；：,.?!;:（）()【】\\[\\]\"'“”‘’]", " ");
        for (String stop : new String[]{"北京", "高考", "真题", "试卷", "试题", "帮我", "给我", "一下", "请问", "请帮我", "我想问", "告诉我", "有没有", "哪些", "什么题"}) {
            s = s.replace(stop, " ");
        }
        return s.replaceAll("\\s+", " ").strip();
    }

    private static double cosine(float[] a, float[] b) {
        int n = Math.min(a.length, b.length);
        double dot = 0, na = 0, nb = 0;
        for (int i = 0; i < n; i++) {
            dot += (double) a[i] * b[i];
            na += (double) a[i] * a[i];
            nb += (double) b[i] * b[i];
        }
        return na == 0 || nb == 0 ? 0 : dot / Math.sqrt(na * nb);
    }

    /** 题库文件签名：文件数 + 总字节数 + 最后修改时间，任一变化即重建索引 */
    private static String docSignature(Path docsDir) {
        long[] acc = new long[3];
        try (Stream<Path> stream = Files.walk(docsDir)) {
            for (Path p : stream.filter(Files::isRegularFile)
                    .filter(x -> x.getFileName().toString().endsWith(".md")).toList()) {
                acc[0]++;
                acc[1] += Files.size(p);
                acc[2] = Math.max(acc[2], Files.getLastModifiedTime(p).toMillis());
            }
            return acc[0] + ":" + acc[1] + ":" + acc[2];
        } catch (IOException e) {
            return "unknown";
        }
    }

    private static List<IndexedQuestion> loadCache(Path cacheFile, String signature) {
        if (!Files.exists(cacheFile)) {
            return null;
        }
        try (DataInputStream in = new DataInputStream(Files.newInputStream(cacheFile))) {
            if (in.readInt() != CACHE_VERSION || !signature.equals(in.readUTF())) {
                return null;
            }
            int count = in.readInt();
            List<IndexedQuestion> out = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                String year = in.readUTF();
                String subject = in.readUTF();
                String fileName = in.readUTF();
                int no = in.readInt();
                String stem = readNullable(in);
                String answer = readNullable(in);
                String semanticText = in.readUTF();
                int dim = in.readInt();
                float[] vector = new float[dim];
                for (int j = 0; j < dim; j++) {
                    vector[j] = in.readFloat();
                }
                out.add(new IndexedQuestion(
                        new ExamQuestionSplitter.ExamQuestion(year, subject, fileName, no, stem, answer, semanticText),
                        vector));
            }
            return out;
        } catch (IOException e) {
            System.out.println("[SemanticRAG] 缓存读取失败，将重建: " + e.getMessage());
            return null;
        }
    }

    private static void saveCache(Path cacheFile, String signature, List<IndexedQuestion> data) {
        try {
            Files.createDirectories(cacheFile.getParent());
            Path tmp = cacheFile.resolveSibling(cacheFile.getFileName() + ".tmp");
            try (DataOutputStream out = new DataOutputStream(Files.newOutputStream(tmp))) {
                out.writeInt(CACHE_VERSION);
                out.writeUTF(signature);
                out.writeInt(data.size());
                for (IndexedQuestion item : data) {
                    ExamQuestionSplitter.ExamQuestion q = item.question;
                    out.writeUTF(q.year());
                    out.writeUTF(q.subject());
                    out.writeUTF(q.fileName());
                    out.writeInt(q.questionNo());
                    writeNullable(out, q.stem());
                    writeNullable(out, q.answer());
                    out.writeUTF(q.semanticText());
                    out.writeInt(item.vector.length);
                    for (float v : item.vector) {
                        out.writeFloat(v);
                    }
                }
            }
            Files.move(tmp, cacheFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            System.out.println("[SemanticRAG] 缓存写入失败（不影响检索）: " + e.getMessage());
        }
    }

    private static String readNullable(DataInputStream in) throws IOException {
        return in.readBoolean() ? in.readUTF() : null;
    }

    private static void writeNullable(DataOutputStream out, String s) throws IOException {
        if (s == null) {
            out.writeBoolean(false);
        } else {
            out.writeBoolean(true);
            out.writeUTF(s);
        }
    }

    private record IndexedQuestion(ExamQuestionSplitter.ExamQuestion question, float[] vector) {
    }

    public record Hit(ExamQuestionSplitter.ExamQuestion question, double score) {
    }
}

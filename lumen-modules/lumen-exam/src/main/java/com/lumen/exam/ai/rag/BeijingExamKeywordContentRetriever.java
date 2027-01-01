package com.lumen.exam.ai.rag;

import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.rag.query.Query;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 北京高考真题知识库检索器（关键词 + 年份/科目元数据）。
 *
 * <p>背景：原实现用英文 ONNX 向量模型（all-minilm-l6-v2）做中文语义检索，
 * 对中文试卷/问句区分度极低，且重复模板会挤占召回结果，导致「2025 北京数学」也检索不到对应文档。
 * 知识库文件名本身已带「年份_北京_科目」元数据，因此这里直接按元数据过滤 + 中文关键词打分，
 * 结果可预测、可解释，也方便在日志里核对命中来源。
 *
 * <p>命中规则：
 * 1. 从问题中识别年份（含「去年/今年/前年」相对年份）与科目（数学文/数学理/文综/理综/9 科）；
 * 2. 命中「试卷/真题/试题/答案/解析」等意图时，优先返回对应年份+科目文档的开头、题目片段与参考答案段；
 * 3. 其他问题按中文二元组重合度打分，返回最相关的若干段落。
 */
public class BeijingExamKeywordContentRetriever implements ContentRetriever {

    private static final Pattern YEAR_PATTERN = Pattern.compile("(?<!\\d)(20\\d{2})(?!\\d)");
    private static final Pattern YEAR_RANGE_PATTERN = Pattern.compile("(20\\d{2})\\s*[-~—–至到]\\s*(20\\d{2})");
    /** 题号级定位：识别「第 9 题」「9 题」，限定 1—2 位，避免把年份当题号 */
    private static final Pattern QUESTION_NO_PATTERN =
            Pattern.compile("第\\s*(\\d{1,2})\\s*题|(?<![\\d])(\\d{1,2})\\s*题");
    /** 中文数字题号：「第一题」「第十二题」「第二十三题」 */
    private static final Pattern CN_QUESTION_NO_PATTERN =
            Pattern.compile("第\\s*([一二三四五六七八九十两]{1,3})\\s*题");
    private static final int CHUNK_SIZE = 900;
    private static final int CHUNK_OVERLAP = 150;
    private static final int MIN_YEAR = 2017;
    private static final int MAX_YEAR = 2026;
    private static final int MAX_RESULTS = 6;
    /** 整卷注入的字符预算：题干区最多占 55%，其余留给答案区，防止长卷答案被从头截断 */
    private static final int PAPER_CHAR_BUDGET = 24000;
    private static final int STEM_BUDGET_RATIO = 55;
    private static final int MAX_PAPER_CHUNKS = 80;
    private static final int MAX_SINGLE_QUESTIONS = 3;

    private static final String[] SUBJECTS = {
            "文综", "理综", "数学文", "数学理", "语文", "数学", "英语", "物理", "化学", "生物", "政治", "历史", "地理"
    };

    /** 知识库只收录北京卷：问题明确提到其他省份 / 全国卷且没提北京时不命中，避免张冠李戴 */
    private static final String[] OTHER_REGIONS = {
            "上海", "天津", "重庆", "河北", "山西", "辽宁", "吉林", "黑龙江", "江苏", "浙江",
            "安徽", "福建", "江西", "山东", "河南", "湖北", "湖南", "广东", "海南", "四川",
            "贵州", "云南", "陕西", "甘肃", "青海", "台湾", "内蒙古", "广西", "西藏", "宁夏",
            "新疆", "香港", "澳门", "全国卷", "全国甲卷", "全国乙卷", "新课标卷"
    };

    /** 新高考前（2017—2019）没有单科卷：物理/化学/生物归「理综」，政治/历史/地理归「文综」 */
    private static final Set<String> OLD_SCIENCE_SUBJECTS = Set.of("物理", "化学", "生物");
    private static final Set<String> OLD_ARTS_SUBJECTS = Set.of("政治", "历史", "地理");

    /** 开放题/写作题的答案占位说明：原卷无参考答案，由模型直接给思路 */
    static final String OPEN_ANSWER_NOTE = "（开放题：原卷未附参考答案，请直接给出解题思路或写作要点）";
    static final String SCOPE_GUIDE = "知识库收录范围（请据此引导用户）：仅收录 2017—2026 年北京卷高考真题与参考答案（共 81 份）。"
            + "2017—2019（新高考前·文理分科）每年 6 份：语文、数学文、数学理、英语、文综（政治/历史/地理合卷）、理综（物理/化学/生物合卷）；"
            + "2020—2026（新高考后·不分科）每年 9 份：语文、数学、英语、物理、化学、生物、政治、历史、地理。"
            + "用户未指定年份和科目时，请先说明该收录范围，并请用户指定「年份 + 科目」（如「2025 北京数学」），再为其调取对应试卷。";
    static final int MIN_YEAR_VALUE = MIN_YEAR;
    static final int MAX_YEAR_VALUE = MAX_YEAR;

    private final List<DocumentChunks> documents = new ArrayList<>();

    public BeijingExamKeywordContentRetriever(Path docsDir) {
        try (Stream<Path> stream = Files.walk(docsDir)) {
            stream.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".md"))
                    .sorted()
                    .forEach(this::loadDocument);
        } catch (IOException e) {
            throw new IllegalStateException("加载北京高考知识库失败: " + docsDir, e);
        }
        log("已加载知识库文档数: " + documents.size());
    }

    /** 从内存试卷文本加载（文件名如 2025_北京_数学.md → 完整原文）：与文件入口共用同一套切分与解析逻辑 */
    public BeijingExamKeywordContentRetriever(Map<String, String> fileTexts) {
        fileTexts.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(e -> loadDocumentText(e.getKey(), e.getValue()));
        log("已加载知识库文档数: " + documents.size() + "（内存文本来源）");
    }

    private void loadDocument(Path file) {
        try {
            loadDocumentText(file.getFileName().toString(), Files.readString(file, StandardCharsets.UTF_8));
        } catch (IOException e) {
            log("读取文档失败: " + file + " -> " + e.getMessage());
        }
    }

    private void loadDocumentText(String fileName, String rawText) {
        String name = fileName.replaceFirst("\\.md$", "");
        String[] parts = name.split("_");
        if (parts.length < 3 || !"北京".equals(parts[1])) {
            return; // 00_总览 等非试卷文档不参与试卷命中
        }
        String year = parts[0];
        String subject = parts[2];
        if (!year.matches("20\\d{2}")) {
            return;
        }
        // 先去掉文件头的 `> 命名规范 / 卷库归属 / 质量评分 ...` 元数据行，避免混入打分与注入内容
        String text = ExamPaperParser.stripHeaderMetadata(rawText);
        ExamPaperParser parser = new ExamPaperParser(List.of(text.split("\n", -1)));
        documents.add(new DocumentChunks(year, subject, fileName, splitChunks(text), parser));
    }

    private List<Chunk> splitChunks(String text) {
        List<Chunk> chunks = new ArrayList<>();
        String[] paragraphs = text.split("\\n\\s*\\n");
        StringBuilder buffer = new StringBuilder();
        int index = 0;
        for (String para : paragraphs) {
            String p = para.strip();
            if (p.isEmpty()) {
                continue;
            }
            if (buffer.length() > CHUNK_OVERLAP && buffer.length() + p.length() > CHUNK_SIZE) {
                chunks.add(new Chunk(index++, buffer.toString()));
                // 保留块尾最多 CHUNK_OVERLAP 字作为下一块的起点（优先从段落边界开始），避免题干/答案被切断后「只见一半」
                String tail = buffer.toString();
                int start = Math.max(0, tail.length() - CHUNK_OVERLAP);
                int boundary = tail.indexOf("\n\n", start);
                if (boundary >= 0 && boundary + 2 < tail.length()) {
                    start = boundary + 2;
                }
                buffer.setLength(0);
                if (start < tail.length()) {
                    buffer.append(tail.substring(start));
                }
            }
            if (p.length() > CHUNK_SIZE * 2) {
                // 超长段落按窗口硬切（带重叠），避免单段过长
                for (int i = 0; i < p.length(); i += CHUNK_SIZE - CHUNK_OVERLAP) {
                    chunks.add(new Chunk(index++, p.substring(i, Math.min(p.length(), i + CHUNK_SIZE))));
                    if (i + CHUNK_SIZE >= p.length()) {
                        break;
                    }
                }
            } else {
                if (buffer.length() > 0) {
                    buffer.append("\n\n");
                }
                buffer.append(p);
            }
        }
        if (buffer.length() > 0) {
            chunks.add(new Chunk(index, buffer.toString()));
        }
        return chunks;
    }

    @Override
    public List<Content> retrieve(Query query) {
        String q = query == null || query.text() == null ? "" : query.text().trim();
        if (q.isEmpty()) {
            return List.of();
        }
        // 知识库只收录北京卷：问题明确指向其他省份 / 全国卷且未提北京时不命中，避免张冠李戴
        String otherRegion = findOtherRegion(q);
        if (otherRegion != null) {
            log("检索 query=[" + q + "] 命中非北京地区[" + otherRegion + "]，未收录，返回说明");
            return List.of(scopeContent("知识库仅收录「北京卷」高考真题（2017—2026 年），未收录「" + otherRegion + "」相关试卷，无法确认。请向用户说明只支持北京卷。"));
        }

        Set<Integer> years = extractYears(q);
        Set<String> subjects = extractSubjects(q);
        Integer questionNo = extractQuestionNo(q);
        boolean paperAsk = q.matches(".*(试卷|真题|试题|原题|考卷|卷子|答案|解析|题目|高考题|考题|整卷|全卷).*");

        // 年份明确超出收录范围（2017—2026）：直接返回未收录说明，不拿其他年份的文档充数
        if (!years.isEmpty() && years.stream().noneMatch(y -> y >= MIN_YEAR && y <= MAX_YEAR)) {
            log("检索 query=[" + q + "] 年份不在收录范围 years=" + years + "，返回未收录说明");
            return List.of(scopeContent("知识库仅收录 2017—2026 年北京卷高考真题，未收录 " + years + " 年，无法确认。请向用户说明已收录年份范围（2017—2026）。"));
        }

        // 索要试卷但没有年份也没有科目：返回收录范围引导，避免随机撒无关片段
        if (paperAsk && years.isEmpty() && subjects.isEmpty()) {
            log("检索 query=[" + q + "] 索要试卷未指定年份/科目，返回收录范围引导");
            return List.of(scopeContent(SCOPE_GUIDE));
        }

        List<DocumentChunks> candidates = filterDocs(years, subjects);
        if (candidates.isEmpty() && !years.isEmpty() && !subjects.isEmpty()) {
            // 年份 + 科目组合不存在（如 2024 文综、2020 数学文）：给出该年份实际收录科目，引导用户确认
            log("检索 query=[" + q + "] 年份+科目组合无匹配 years=" + years + " subjects=" + subjects);
            return List.of(scopeContent(buildComboGuidance(years, subjects)));
        }
        if (candidates.isEmpty()) {
            // 放宽：先只按科目，再只按年份，最后全库
            candidates = filterDocs(Set.of(), subjects);
        }
        if (candidates.isEmpty()) {
            candidates = filterDocs(years, Set.of());
        }
        if (candidates.isEmpty()) {
            candidates = documents;
        }
        if (candidates.isEmpty()) {
            return List.of();
        }

        // 题号级定位：没给年份/科目时先引导，避免在全库盲定位多份同题号
        if (questionNo != null && years.isEmpty() && subjects.isEmpty()) {
            return List.of(scopeContent(SCOPE_GUIDE + " 查询某一道具体试题时，请同时给出「年份 + 科目 + 第 N 题」。"));
        }
        // 题号级定位优先于整卷注入：只抽取该试题干 + 对应答案/解析，避免在数万字里让模型自行找题
        if (questionNo != null && !candidates.isEmpty()) {
            List<Content> single = pickForQuestionNo(candidates, questionNo);
            if (!single.isEmpty()) {
                log("检索 query=[" + q + "] years=" + years + " subjects=" + subjects
                        + " questionNo=" + questionNo + " hits=" + single.size()
                        + " sources=" + single.stream().map(c -> c.textSegment().metadata().getString("file_name")).distinct().toList());
                return single;
            }
            log("检索 query=[" + q + "] questionNo=" + questionNo + " 未定位到，返回未收录说明");
            return List.of(scopeContent("在 " + candidates.stream().map(d -> d.fileName).distinct().toList()
                    + " 中未能定位到第 " + questionNo + " 题，请核对题号或对照对应 PDF；禁止推测或编造题目、答案与解析。"));
        }

        boolean paperMode = paperAsk && (!years.isEmpty() || !subjects.isEmpty());
        List<ChunkRef> picked = paperMode
                ? pickForPaper(candidates)
                : pickForQuestion(candidates, q, years.isEmpty() && subjects.isEmpty());

        int limit = paperMode ? MAX_PAPER_CHUNKS : MAX_RESULTS;
        List<Content> results = new ArrayList<>();
        for (ChunkRef ref : picked) {
            if (results.size() >= limit) {
                break;
            }
            String text = "【出处：" + ref.doc.fileName + "｜" + ref.doc.year + " 北京 " + ref.doc.subject + "】\n" + ref.chunk.text;
            results.add(Content.from(TextSegment.from(text, Metadata.from("file_name", ref.doc.fileName))));
        }
        log("检索 query=[" + q + "] years=" + years + " subjects=" + subjects
                + " candidates=" + candidates.size() + " hits=" + results.size()
                + " sources=" + picked.stream().map(r -> r.doc.fileName).distinct().toList());
        return results;
    }

    /**
     * 题号级定位：题干区与答案区按题号成对抽取；切分失败时逐级兜底。
     * 只要候选卷中确实存在该数字题号，就一定返回原文上下文，绝不误报「题库里有但找不到」。
     */
    private List<Content> pickForQuestionNo(List<DocumentChunks> docs, int no) {
        List<Content> out = new ArrayList<>();
        for (DocumentChunks doc : docs) {
            if (out.size() >= MAX_SINGLE_QUESTIONS) {
                break;
            }
            ExamPaperParser paper = doc.parser;
            ExamPaperParser.QuestionParts parts = paper.question(no);
            String stem = parts.stem();
            String answer = parts.answer();
            boolean exact = stem != null && answer != null;
            if (!exact) {
                // 全文宽松扫描都没有这个题号 → 这份卷确实没有该题，继续看下一份候选卷
                if (!paper.hasQuestion(no)) {
                    continue;
                }
                if (stem == null) {
                    stem = paper.contextAround(no);
                }
                if (answer == null) {
                    answer = paper.answerTableContext(no);
                }
                // 开放题 / 写作题：原卷没有参考答案，但题干完整 —— 正常出题卡，解析由模型给
                if (stem != null && answer == null) {
                    String open = "【单题定位｜出处：" + doc.fileName + "｜" + doc.year + " 北京 " + doc.subject
                            + "｜第 " + no + " 题】\n【题干】\n" + stem + "\n【参考答案与解析】\n" + OPEN_ANSWER_NOTE;
                    out.add(Content.from(TextSegment.from(open, Metadata.from("file_name", doc.fileName))));
                    continue;
                }
                if (stem == null || answer == null) {
                    String fallback = buildQuestionFallbackContext(doc, no, stem, answer);
                    if (fallback == null) {
                        continue;
                    }
                    out.add(Content.from(TextSegment.from(fallback, Metadata.from("file_name", doc.fileName))));
                    continue;
                }
            }
            StringBuilder sb = new StringBuilder();
            sb.append("【单题定位｜出处：").append(doc.fileName).append("｜").append(doc.year)
                    .append(" 北京 ").append(doc.subject).append("｜第 ").append(no).append(" 题】\n");
            sb.append("【题干】\n").append(stem).append("\n【参考答案与解析】\n").append(answer);
            if (!exact) {
                sb.append("\n（说明：按题号精确切分未完全对齐，以上为原文上下文，请按题号核对）");
            }
            out.add(Content.from(TextSegment.from(sb.toString(), Metadata.from("file_name", doc.fileName))));
        }
        return out;
    }

    /** 最后一层兜底：把题干区与答案区的原文窗口一并交给模型，确保库里有内容就绝不返回「找不到」 */
    private String buildQuestionFallbackContext(DocumentChunks doc, int no, String stem, String answer) {
        StringBuilder sb = new StringBuilder();
        sb.append("【单题上下文｜出处：").append(doc.fileName).append("｜").append(doc.year)
                .append(" 北京 ").append(doc.subject).append("｜第 ").append(no).append(" 题】\n");
        ExamPaperParser paper = doc.parser;
        if (stem != null) {
            sb.append("【题干】\n").append(stem).append('\n');
        } else {
            String around = paper.contextAround(no);
            if (around != null && !around.isBlank()) {
                sb.append("【题干区上下文（请核对第 ").append(no).append(" 题）】\n")
                        .append(around).append('\n');
            }
        }
        if (answer != null) {
            sb.append("【参考答案与解析】\n").append(answer).append('\n');
        } else if (paper.answerLine() < paper.lineCount()) {
            sb.append("【答案区上下文（请核对第 ").append(no).append(" 题）】\n")
                    .append(paper.joinLines(Math.max(0, paper.answerLine() - 10),
                            Math.min(paper.lineCount(), paper.answerLine() + 60)))
                    .append('\n');
        }
        sb.append("（说明：答案未与题号逐条对齐，以上为原文上下文，请按题号核对；未标注时须据实说明，禁止推测。）");
        String text = sb.toString().strip();
        return text.contains("【题干") || text.contains("【答案区") ? text : null;
    }

    private int findAnswerChunkIndex(DocumentChunks doc) {
        for (int i = 1; i < doc.chunks.size(); i++) {
            for (String line : doc.chunks.get(i).text.split("\n")) {
                if (ExamPaperParser.isAnswerDivider(line)) {
                    return i;
                }
            }
        }
        // 无独立分隔行时，用已定位的答案区首行反查所在分块，避免答案区被题干预算挤掉
        List<String> lines = doc.parser.lines();
        int answerLine = doc.parser.answerLine();
        if (answerLine < lines.size()) {
            String marker = lines.get(answerLine).strip();
            if (marker.length() >= 4) {
                for (int i = 0; i < doc.chunks.size(); i++) {
                    if (doc.chunks.get(i).text.contains(marker)) {
                        return i;
                    }
                }
            }
        }
        return doc.chunks.size();
    }

    /**
     * 试卷类问题：按上下文字符预算注入，题干区与答案区分开配额。
     * 原实现从头取固定 36 段，长卷（如 2023 数学、2024 英语）答案区位于后半段会被整体截断。
     */
    private List<ChunkRef> pickForPaper(List<DocumentChunks> docs) {
        List<ChunkRef> out = new ArrayList<>();
        int perDocBudget = Math.max(8000, PAPER_CHAR_BUDGET / Math.min(docs.size(), 3));
        int stemBudget = perDocBudget * STEM_BUDGET_RATIO / 100;
        int answerBudget = perDocBudget - stemBudget;
        for (DocumentChunks doc : docs) {
            int answerStart = findAnswerChunkIndex(doc);
            int stemUsed = 0;
            // 卷头与所有题干优先按顺序取，直到题干预算用尽
            for (int i = 0; i < answerStart && i < doc.chunks.size(); i++) {
                int len = doc.chunks.get(i).text.length();
                if (i > 0 && stemUsed + len > stemBudget) {
                    break;
                }
                out.add(new ChunkRef(doc, doc.chunks.get(i)));
                stemUsed += len;
            }
            // 答案区独立配额，保证长卷参考答案与解析进入上下文
            int answerUsed = 0;
            for (int i = answerStart; i < doc.chunks.size(); i++) {
                int len = doc.chunks.get(i).text.length();
                if (answerUsed + len > answerBudget) {
                    break;
                }
                out.add(new ChunkRef(doc, doc.chunks.get(i)));
                answerUsed += len;
            }
        }
        return out;
    }

    /** 普通问答：按中文二元组重合度 + 科目/年份命中打分 */
    private List<ChunkRef> pickForQuestion(List<DocumentChunks> docs, String q, boolean plainChat) {
        Set<String> queryTerms = new LinkedHashSet<>();
        String cleaned = q.replaceAll("[\\s，。？！、；：,.?!;:（）()【】\\[\\]\"'“”‘’]", "");
        for (String stop : new String[]{"北京", "高考", "真题", "试卷", "试题", "答案", "解析", "帮我", "给我", "一下", "请问", "怎么", "什么", "哪些", "如何", "去年", "今年", "前年", "最近", "近年", "这题", "这道题"}) {
            cleaned = cleaned.replace(stop, " ");
        }
        for (String part : cleaned.split("\\s+")) {
            if (part.length() < 2) {
                continue;
            }
            for (int i = 0; i + 2 <= part.length(); i++) {
                queryTerms.add(part.substring(i, i + 2));
            }
            if (part.length() <= 8) {
                queryTerms.add(part);
            }
        }
        if (queryTerms.isEmpty()) {
            if (plainChat) {
                return List.of();
            }
            // 没有有效关键词时，若指定了科目/年份，返回其文档开头
            List<ChunkRef> fallback = new ArrayList<>();
            for (DocumentChunks doc : docs) {
                if (!doc.chunks.isEmpty()) {
                    fallback.add(new ChunkRef(doc, doc.chunks.get(0)));
                }
            }
            return fallback;
        }

        List<ChunkRef> scored = new ArrayList<>();
        for (DocumentChunks doc : docs) {
            for (Chunk chunk : doc.chunks) {
                int score = 0;
                for (String term : queryTerms) {
                    int idx = chunk.text.indexOf(term);
                    if (idx >= 0) {
                        score += term.length() >= 3 ? 3 : 2;
                    }
                }
                if (score > 0) {
                    scored.add(new ChunkRef(doc, chunk, score));
                }
            }
        }
        if (scored.isEmpty()) {
            if (plainChat) {
                return List.of();
            }
            // 没有任何词命中时，返回候选文档开头，避免"检索到了却完全不给内容"
            List<ChunkRef> fallback = new ArrayList<>();
            for (DocumentChunks doc : docs) {
                if (!doc.chunks.isEmpty()) {
                    fallback.add(new ChunkRef(doc, doc.chunks.get(0)));
                }
            }
            return fallback;
        }
        scored.sort(Comparator.comparingInt((ChunkRef r) -> r.score).reversed());
        // 同一文档最多取 3 段，保证来源多样
        List<ChunkRef> picked = new ArrayList<>();
        java.util.Map<String, Integer> perDoc = new java.util.HashMap<>();
        for (ChunkRef ref : scored) {
            int count = perDoc.getOrDefault(ref.doc.fileName, 0);
            if (count >= 3) {
                continue;
            }
            perDoc.put(ref.doc.fileName, count + 1);
            picked.add(ref);
            if (picked.size() >= MAX_RESULTS) {
                break;
            }
        }
        return picked;
    }

    private List<DocumentChunks> filterDocs(Set<Integer> years, Set<String> subjects) {
        List<DocumentChunks> out = new ArrayList<>();
        for (DocumentChunks doc : documents) {
            if (!years.isEmpty() && !years.contains(Integer.parseInt(doc.year))) {
                continue;
            }
            if (!subjects.isEmpty() && !matchesSubject(doc.subject, subjects)) {
                continue;
            }
            out.add(doc);
        }
        return out;
    }

    static boolean matchesSubject(String docSubject, Set<String> subjects) {
        for (String s : subjects) {
            if (docSubject.equals(s)) {
                return true;
            }
            if ("数学".equals(s) && docSubject.startsWith("数学")) {
                return true; // 通用「数学」同时命中数学文/数学理
            }
            // 新高考前（2017—2019）只有综合卷：物理/化学/生物归「理综」，政治/历史/地理归「文综」
            if ("理综".equals(docSubject) && OLD_SCIENCE_SUBJECTS.contains(s)) {
                return true;
            }
            if ("文综".equals(docSubject) && OLD_ARTS_SUBJECTS.contains(s)) {
                return true;
            }
        }
        return false;
    }

    public static Integer extractQuestionNo(String q) {
        if (q == null) {
            return null;
        }
        Matcher m = QUESTION_NO_PATTERN.matcher(q);
        if (m.find()) {
            String num = m.group(1) != null ? m.group(1) : m.group(2);
            int no = Integer.parseInt(num);
            if (no >= 1 && no <= 99) {
                return no;
            }
        }
        // 中文数字题号：「第一题」「第十题」「第十二题」「第二十三题」
        Matcher cm = CN_QUESTION_NO_PATTERN.matcher(q);
        if (cm.find()) {
            Integer no = cnQuestionNo(cm.group(1));
            if (no != null && no >= 1 && no <= 99) {
                return no;
            }
        }
        return null;
    }

    /** 中文数字（一—九十九）转题号：「一」→1、「十二」→12、「二十三」→23、「两」→2 */
    private static Integer cnQuestionNo(String cn) {
        if (cn == null || cn.isEmpty()) {
            return null;
        }
        String digits = "零一二三四五六七八九";
        int ten = cn.indexOf('十');
        if (ten >= 0) {
            String left = cn.substring(0, ten);
            String right = cn.substring(ten + 1);
            int tens = 1;
            if (!left.isEmpty()) {
                char lc = left.charAt(left.length() - 1);
                if (lc == '两') {
                    tens = 2;
                } else {
                    int idx = digits.indexOf(lc);
                    if (idx <= 0) {
                        return null;
                    }
                    tens = idx;
                }
            }
            int ones = 0;
            if (!right.isEmpty()) {
                int idx = digits.indexOf(right.charAt(0));
                if (idx <= 0) {
                    return null;
                }
                ones = idx;
            }
            return tens * 10 + ones;
        }
        char last = cn.charAt(cn.length() - 1);
        if (last == '两') {
            return 2;
        }
        int idx = digits.indexOf(last);
        return idx > 0 ? idx : null;
    }

    static Set<Integer> extractYears(String q) {
        Set<Integer> years = new LinkedHashSet<>();
        Matcher m = YEAR_PATTERN.matcher(q);
        while (m.find()) {
            int y = Integer.parseInt(m.group(1));
            if (y >= 2010 && y <= 2030) {
                years.add(y);
            }
        }
        // 年份区间：如「2022-2024」「2022 至 2024」
        Matcher rm = YEAR_RANGE_PATTERN.matcher(q);
        while (rm.find()) {
            int y1 = Integer.parseInt(rm.group(1));
            int y2 = Integer.parseInt(rm.group(2));
            if (y1 <= y2 && y2 - y1 <= 15) {
                for (int y = Math.max(y1, 2010); y <= Math.min(y2, 2030); y++) {
                    years.add(y);
                }
            }
        }
        // 相对年份锚定到题库最新收录年份，跨年后「今年」仍指向最近一份已收录试卷
        int now = Math.min(LocalDate.now().getYear(), MAX_YEAR);
        // 相对年份区间：近 N 年 → 展开成具体年份集合（不加约束时再靠关键词打分兜底）
        boolean rangeAsked = true;
        if (q.contains("近十年") || q.contains("最近十年") || q.contains("历年") || q.contains("最近几年") || q.contains("近几年")) {
            for (int y = MIN_YEAR; y <= now; y++) {
                years.add(y);
            }
        } else if (q.contains("近五年") || q.contains("最近五年")) {
            for (int y = now - 4; y <= now; y++) {
                years.add(y);
            }
        } else if (q.contains("近三年") || q.contains("最近三年")) {
            for (int y = now - 2; y <= now; y++) {
                years.add(y);
            }
        } else if (q.contains("近两年") || q.contains("最近两年")) {
            for (int y = now - 1; y <= now; y++) {
                years.add(y);
            }
        } else {
            rangeAsked = false;
        }
        if (!rangeAsked) {
            // 单点相对年份：去年 / 今年 / 前年
            if (q.contains("去年")) {
                years.add(now - 1);
            }
            if (q.contains("今年")) {
                years.add(now);
            }
            if (q.contains("前年")) {
                years.add(now - 2);
            }
        }
        return years;
    }

    static Set<String> extractSubjects(String q) {
        Set<String> subjects = new LinkedHashSet<>();
        if (q.contains("文科综合") || q.contains("文综")) {
            subjects.add("文综");
        }
        if (q.contains("理科综合") || q.contains("理综")) {
            subjects.add("理综");
        }
        if (q.contains("文科数学") || q.contains("数学文") || q.contains("数学（文）") || q.contains("数学(文)") || q.contains("文数")) {
            subjects.add("数学文");
        }
        if (q.contains("理科数学") || q.contains("数学理") || q.contains("数学（理）") || q.contains("数学(理)") || q.contains("理数")) {
            subjects.add("数学理");
        }
        for (String s : SUBJECTS) {
            if (s.startsWith("数学")) {
                continue;
            }
            if (q.contains(s)) {
                subjects.add(s);
            }
        }
        // 没写文/理，只写「数学」：同时匹配数学文 / 数学理 / 数学（即使同时问了其他科目也要识别）
        if (q.contains("数学") && !subjects.contains("数学文") && !subjects.contains("数学理")) {
            subjects.add("数学");
        }
        return subjects;
    }

    /** 问题里明确出现非北京省份 / 全国卷（且没提北京）时返回该词，用于拒答提示 */
    static String findOtherRegion(String q) {
        if (q.contains("北京")) {
            return null;
        }
        for (String region : OTHER_REGIONS) {
            if (q.contains(region)) {
                return region;
            }
        }
        return null;
    }

    /** 年份 + 科目组合不存在时的说明：列出请求年份实际收录的科目，方便模型向用户解释 */
    private String buildComboGuidance(Set<Integer> years, Set<String> subjects) {
        StringBuilder sb = new StringBuilder();
        sb.append("未找到「").append(years).append(" 年 + ").append(subjects).append("」完全匹配的北京卷文档，无法确认。");
        for (int y : years) {
            if (y < MIN_YEAR || y > MAX_YEAR) {
                continue;
            }
            Set<String> actual = new LinkedHashSet<>();
            for (DocumentChunks doc : documents) {
                if (Integer.parseInt(doc.year) == y) {
                    actual.add(doc.subject);
                }
            }
            sb.append(y).append(" 年北京卷实际收录科目：").append(String.join("、", actual)).append("；");
        }
        sb.append("请据实告知用户该年份/科目未收录，并提示可改问上述已收录科目。");
        return sb.toString();
    }

    /** 收录范围 / 未收录说明类的检索结果（不带具体试卷出处） */
    static Content scopeContent(String text) {
        return Content.from(TextSegment.from("【知识库收录范围｜未收录说明】\n" + text,
                Metadata.from("file_name", "知识库收录范围")));
    }

    private void log(String msg) {
        System.out.println("[KeywordRAG] " + msg);
    }

    private record Chunk(int index, String text) {
    }

    List<DocumentChunks> documents() {
        return documents;
    }

    record DocumentChunks(String year, String subject, String fileName, List<Chunk> chunks,
                          ExamPaperParser parser) {
    }

    private static final class ChunkRef {
        final DocumentChunks doc;
        final Chunk chunk;
        final int score;

        ChunkRef(DocumentChunks doc, Chunk chunk) {
            this(doc, chunk, 0);
        }

        ChunkRef(DocumentChunks doc, Chunk chunk, int score) {
            this.doc = doc;
            this.chunk = chunk;
            this.score = score;
        }
    }
}

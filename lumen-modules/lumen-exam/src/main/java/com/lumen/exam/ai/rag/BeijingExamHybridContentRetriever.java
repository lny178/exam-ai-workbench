package com.lumen.exam.ai.rag;

import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.rag.query.Query;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 混合检索器：确定性条件硬过滤 + 中文语义单题召回。
 *
 * <p>分工原则：
 * <ul>
 *   <li>「2025 北京数学第 9 题」「2025 数学试卷」「去年理综」等带年份/科目/题号的问题，
 *       交由 {@link BeijingExamKeywordContentRetriever} 精确处理，保证零串卷、零误报；</li>
 *   <li>「单调性怎么判断」「函数和导数相关的题」「2025 数学里考了哪些导数」这类
 *       按题意/知识点提问，走 {@link BeijingExamSemanticIndex} 中文向量召回具体单题，
 *       并附带「年份 + 科目 + 题号 + 文件名」出处，实现问单调性→返回某年某科第 N 题。</li>
 * </ul>
 */
public class BeijingExamHybridContentRetriever implements ContentRetriever {

    /** BGE-small-zh-v1.5 中文余弦相似度阈值：中文向量基础分偏高（闲聊约 0.48），0.56 以上才算实质题意命中 */
    private static final double DEFAULT_MIN_SCORE = 0.56;
    private static final int MAX_SEMANTIC_HITS = 6;
    /** 纯寒暄/无关对话：直接跳过语义检索，避免试卷内容污染闲聊 */
    private static final Pattern PLAIN_CHAT_PATTERN = Pattern.compile(
            "^(你好|您好|嗨|hi|hello|在吗|谢谢|感谢|再见|拜拜|你是谁|你能做什么|代考|作弊).*$");

    private final BeijingExamKeywordContentRetriever keyword;
    private final BeijingExamSemanticIndex semantic;
    private final double minScore;

    public BeijingExamHybridContentRetriever(Path docsDir) {
        this(new BeijingExamKeywordContentRetriever(docsDir), new BeijingExamSemanticIndex(docsDir), DEFAULT_MIN_SCORE);
    }

    public BeijingExamHybridContentRetriever(BeijingExamKeywordContentRetriever keyword,
                                             BeijingExamSemanticIndex semantic, double minScore) {
        this.keyword = keyword;
        this.semantic = semantic;
        this.minScore = minScore;
    }

    @Override
    public List<Content> retrieve(Query query) {
        String q = query == null || query.text() == null ? "" : query.text().trim();
        if (q.isEmpty()) {
            return List.of();
        }
        Set<Integer> years = BeijingExamKeywordContentRetriever.extractYears(q);
        Set<String> subjects = BeijingExamKeywordContentRetriever.extractSubjects(q);
        Integer questionNo = BeijingExamKeywordContentRetriever.extractQuestionNo(q);
        boolean paperAsk = q.matches(".*(试卷|真题|试题|原题|考卷|卷子|答案|解析|题目|高考题|考题|整卷|全卷).*");

        // 以下情况全部走确定性检索：非北京卷拒答、年份超范围、索要收录范围、题号精确定位、整卷调取、闲聊
        if (PLAIN_CHAT_PATTERN.matcher(q).matches()
                || BeijingExamKeywordContentRetriever.findOtherRegion(q) != null
                || (!years.isEmpty() && years.stream().anyMatch(y -> y < BeijingExamKeywordContentRetriever.MIN_YEAR_VALUE
                        || y > BeijingExamKeywordContentRetriever.MAX_YEAR_VALUE))
                || (paperAsk && years.isEmpty() && subjects.isEmpty())
                || questionNo != null
                || (paperAsk && (!years.isEmpty() || !subjects.isEmpty()))
                || (!years.isEmpty() && !subjects.isEmpty() && !hasCombo(years, subjects))) {
            return keyword.retrieve(query);
        }

        // 按题意/知识点提问：中文向量逐题召回，年份/科目作为硬过滤条件
        List<BeijingExamSemanticIndex.Hit> hits = semantic.search(q, years, subjects, MAX_SEMANTIC_HITS, minScore);
        if (hits.isEmpty()) {
            return keyword.retrieve(query);
        }
        List<Content> out = new ArrayList<>(hits.size());
        for (BeijingExamSemanticIndex.Hit hit : hits) {
            ExamQuestionSplitter.ExamQuestion question = hit.question();
            StringBuilder sb = new StringBuilder();
            sb.append("【语义命中单题｜出处：").append(question.fileName()).append("｜").append(question.year())
                    .append(" 北京 ").append(question.subject()).append("｜第 ").append(question.questionNo())
                    .append(" 题｜相似度 ").append(String.format("%.2f", hit.score())).append("】\n");
            if (question.stem() != null) {
                sb.append("【题干】\n").append(question.stem()).append('\n');
            }
            if (question.answer() != null) {
                sb.append("【参考答案与解析】\n").append(question.answer());
            }
            sb.append("\n（请围绕命中的这几道题作答，逐题标注出处；未收录的内容据实说明，禁止推测。）");
            out.add(Content.from(TextSegment.from(sb.toString(), Metadata.from("file_name", question.fileName()))));
        }
        System.out.println("[HybridRAG] 语义命中 query=[" + q + "] years=" + years + " subjects=" + subjects
                + " hits=" + out.size() + " top=" + hits.get(0).question().fileName()
                + "#" + hits.get(0).question().questionNo() + " score="
                + String.format("%.3f", hits.get(0).score()));
        return out;
    }

    /** 年份+科目组合是否有对应试卷（无组合时交由关键词检索器给出收录引导） */
    private boolean hasCombo(Set<Integer> years, Set<String> subjects) {
        for (BeijingExamKeywordContentRetriever.DocumentChunks doc : keyword.documents()) {
            if (years.contains(Integer.parseInt(doc.year()))
                    && BeijingExamKeywordContentRetriever.matchesSubject(doc.subject(), subjects)) {
                return true;
            }
        }
        return false;
    }

    public int indexedQuestionCount() {
        return semantic.questionCount();
    }
}

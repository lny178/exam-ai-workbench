package com.lumen.exam.ai.rag;

import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.query.Query;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 混合检索回归：确定性路由不回退 + 中文语义按题意命中单题。
 */
class BeijingExamHybridContentRetrieverTest {

    private static BeijingExamHybridContentRetriever retriever;

    @BeforeAll
    static void init() {
        retriever = new BeijingExamHybridContentRetriever(Path.of("src/main/resources/docs"));
    }

    private static List<String> retrieve(String q) {
        return retriever.retrieve(Query.from(q)).stream()
                .map(Content::textSegment).map(t -> t.text()).toList();
    }

    @Test
    @DisplayName("按题切片：81 份卷产出足够数量的单题向量")
    void splitProducesQuestionVectors() {
        assertTrue(retriever.indexedQuestionCount() >= 800,
                "单题数量异常: " + retriever.indexedQuestionCount());
    }

    @Test
    @DisplayName("语义命中：问「单调性怎么判断」返回带出处的具体单题")
    void semanticQuestionReturnsProvenance() {
        List<String> results = retrieve("单调性怎么判断");
        assertFalse(results.isEmpty(), "语义检索未返回任何单题");
        String first = results.get(0);
        assertTrue(first.contains("【语义命中单题｜出处："), first);
        assertTrue(first.contains(" 北京 "), first);
        assertTrue(first.contains("第 ") && first.contains(" 题"), first);
        System.out.println("[语义测试] 单调性 top1 摘要: " + first.substring(0, Math.min(220, first.length())));
    }

    @Test
    @DisplayName("语义命中 + 年份科目硬过滤：2025 数学导数题只返回 2025 数学")
    void semanticWithMetadataFilter() {
        List<String> results = retrieve("2025 数学导数相关的题");
        assertFalse(results.isEmpty(), "年份科目内的语义检索未命中");
        for (String text : results) {
            assertTrue(text.contains("2025_北京_数学.md"), "串卷了: " + text.substring(0, 120));
        }
    }

    @Test
    @DisplayName("确定性路由：题号精确定位仍走关键词检索，不被语义替换")
    void exactQuestionStillDeterministic() {
        List<String> results = retrieve("2025 北京数学第9题答案");
        assertEquals(1, results.size());
        assertTrue(results.get(0).contains("【单题定位｜出处：2025_北京_数学.md"));
    }

    @Test
    @DisplayName("确定性路由：索要整卷仍走关键词检索")
    void wholePaperStillDeterministic() {
        List<String> results = retrieve("2025 北京数学试卷");
        assertFalse(results.isEmpty());
        assertTrue(results.get(0).contains("【出处：2025_北京_数学.md"));
    }

    @Test
    @DisplayName("闲聊与非北京卷不注入试卷内容")
    void plainChatAndOtherRegion() {
        assertTrue(retrieve("你好").isEmpty(), "闲聊不应注入试卷内容");
        String other = retrieve("上海高考数学导数题").get(0);
        assertTrue(other.contains("未收录「上海」"));
    }
}

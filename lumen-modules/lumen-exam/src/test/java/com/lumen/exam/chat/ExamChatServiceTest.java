package com.lumen.exam.chat;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import com.lumen.exam.ai.rag.BeijingExamHybridContentRetriever;
import com.lumen.exam.crawler.CrawlerClient;
import com.lumen.exam.knowledge.ExamKnowledgeIndex;
import com.lumen.exam.service.PaperFileService;
import com.lumen.exam.service.PaperPageService;
import com.lumen.exam.service.PaperStorage;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 对话事件协议离线单测（使用假模型流，不调用真实大模型、不消耗 token）。
 */
class ExamChatServiceTest {

    private static Path paperRoot;
    private static ExamPaperTextSourceHolder sources;

    private static final class ExamPaperTextSourceHolder {
        final com.lumen.exam.knowledge.ExamPaperTextSource.ClasspathMd md =
                new com.lumen.exam.knowledge.ExamPaperTextSource.ClasspathMd();
    }

    @BeforeAll
    static void init() {
        paperRoot = Path.of(System.getProperty("exam.paper-root", "doc/北京高考真题PDF"));
        sources = new ExamPaperTextSourceHolder();
    }

    /** 轻量构造 ExamKnowledgeIndex 替代（mock retriever 返回固定检索内容，专注测协议） */
    private ExamChatService buildService(AnswerStreamer streamer) {
        ExamKnowledgeIndex index = mock(ExamKnowledgeIndex.class);
        BeijingExamHybridContentRetriever retriever =
                new BeijingExamHybridContentRetriever(Path.of("src/main/resources/docs"));
        when(index.retriever()).thenReturn(retriever);
        PaperStorage storage = new PaperStorage(paperRoot.toString());
        PaperFileService fileService = new PaperFileService(storage);
        PaperPageService pageService = new PaperPageService(fileService, storage);
        ExamChatProperties props = new ExamChatProperties();
        ExamChatMemory memory = new ExamChatMemory(props, new ObjectMapper(), null);
        return new ExamChatService(index, fileService, pageService, new ExamWritingResolver(index), new ObjectMapper(),
                streamer, props, memory, new CrawlerClient("http://127.0.0.1:8001", 3000));
    }

    private static final class RecordingSink implements ExamChatService.EventSink {
        final List<String> names = new ArrayList<>();
        final List<String> datas = new ArrayList<>();
        boolean completed;
        Throwable error;

        @Override
        public void onEvent(String eventName, String data) {
            names.add(eventName);
            datas.add(data);
        }

        @Override
        public void onComplete() {
            completed = true;
        }

        @Override
        public void onError(Throwable error) {
            this.error = error;
        }
    }

    private AnswerStreamer fakeStreamer(String reply) {
        return (messages, cb) -> {
            cb.onToken(reply);
            cb.onComplete();
        };
    }

    @Test
    void paperRequestEmitsPaperCardsWithoutCallingModel() {
        assumeTrue(Files.isDirectory(paperRoot),
                "缺少试卷库目录 " + paperRoot.toAbsolutePath() + "，跳过依赖真实 PDF 的用例");
        ExamChatService service = buildService((messages, cb) -> cb.onError(new AssertionError("不该调用模型")));
        RecordingSink sink = new RecordingSink();
        service.chat("s1", "default", "给我2025年历史试卷", sink);
        assertTrue(sink.completed, () -> "未收到完成事件，error=" + sink.error + "，events=" + sink.names);
        assertTrue(sink.error == null, () -> "chat 抛出异常: " + sink.error);
        assertEquals("paper", sink.names.get(0));
        assertTrue(sink.datas.get(0).contains("2025"));
        assertTrue(sink.datas.get(0).contains("/exam/papers/2025/"));
    }

    @Test
    void exactQuestionEmitsCardFirstThenStreamingTokens() throws Exception {
        ExamChatService service = buildService(fakeStreamer("解析：这是依据句。"));
        RecordingSink sink = new RecordingSink();
        service.chat("s2", "default", "2026北京语文第11题", sink);
        assertTrue(sink.completed);
        assertEquals("question", sink.names.get(0), "题卡事件必须最先推送");
        // 后续默认事件（null name）是 token，内容为 JSON 字符串包装（前端 JSON.parse 还原）
        assertTrue(sink.names.get(1) == null);
        String parsed = new ObjectMapper().readValue(sink.datas.get(1), String.class);
        assertEquals("解析：这是依据句。", parsed);
    }

    @Test
    void ordinaryQuestionStreamsJsonEncodedTokensWithSpacePreserved() throws Exception {
        ExamChatService service = buildService(fakeStreamer("left out"));
        RecordingSink sink = new RecordingSink();
        service.chat("s3", "default", "单调性怎么判断", sink);
        assertTrue(sink.completed);
        assertTrue(sink.names.stream().allMatch(n -> n == null));
        String joined = "";
        for (String d : sink.datas) {
            joined += new ObjectMapper().readValue(d, String.class);
        }
        assertEquals("left out", joined, "JSON 包装拼接后英文空格必须保留");
    }
}

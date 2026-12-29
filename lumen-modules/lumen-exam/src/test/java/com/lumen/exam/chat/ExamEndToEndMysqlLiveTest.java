package com.lumen.exam.chat;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import com.lumen.exam.crawler.CrawlerClient;
import com.lumen.exam.knowledge.ExamKnowledgeIndex;
import com.lumen.exam.knowledge.ExamPaperTextSource;
import com.lumen.exam.knowledge.ExamQuestionRepository;
import com.lumen.exam.service.PaperFileService;
import com.lumen.exam.service.PaperPageService;
import com.lumen.exam.service.PaperStorage;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 端到端真实链路验证：MySQL 题库 -> 混合检索器 -> question 题卡事件 -> Agnes 流式解析。
 */
class ExamEndToEndMysqlLiveTest {

    @Test
    @EnabledIfEnvironmentVariable(named = "AGNES_API_KEY", matches = ".+")
    void chatFromMySqlWithRealModel() throws Exception {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:mysql://127.0.0.1:3306/ruoyi-ai?useUnicode=true&characterEncoding=utf8&useSSL=false&serverTimezone=GMT%2B8&allowPublicKeyRetrieval=true",
                "root", "root");
        ExamQuestionRepository repo = new ExamQuestionRepository(new JdbcTemplate(ds), ds);
        String paperRoot = System.getProperty("exam.paper-root", "doc/北京高考真题PDF");
        PaperStorage storage = new PaperStorage(paperRoot);

        ExamKnowledgeIndex index = new ExamKnowledgeIndex(
                new ExamPaperTextSource.MySql(repo),
                new ExamPaperTextSource.ClasspathMd(),
                "mysql",
                "target/exam-question-vectors-ruoyi.bin");

        ExamChatProperties props = new ExamChatProperties();
        props.setBaseUrl("https://api.agnes-ai.cn/v1");
        props.setApiKey(System.getenv("AGNES_API_KEY"));
        props.setModelName("agnes-3.0-flash");

        ExamChatService service = new ExamChatService(index, new PaperFileService(storage),
                new PaperPageService(new PaperFileService(storage), storage), new ExamWritingResolver(index),
                new ObjectMapper(), new AnswerStreamer.OpenAi(props), props,
                new ExamChatMemory(props, new ObjectMapper(), null),
                new CrawlerClient("http://127.0.0.1:8001", 3000));

        ObjectMapper json = new ObjectMapper();
        List<String> tokenEvents = new ArrayList<>();
        String[] cardHolder = new String[1];
        Throwable[] errorHolder = new Throwable[1];
        StringBuilder tokens = new StringBuilder();
        java.util.concurrent.CountDownLatch doneLatch = new java.util.concurrent.CountDownLatch(1);

        service.chat("e2e-test", "default", "2026北京语文第11题", new ExamChatService.EventSink() {
            @Override
            public void onEvent(String eventName, String data) {
                if ("question".equals(eventName)) {
                    cardHolder[0] = data;
                } else if (eventName == null) {
                    tokenEvents.add(data);
                    try {
                        tokens.append(json.readValue(data, String.class));
                    } catch (Exception ignored) {
                    }
                }
            }

            @Override
            public void onComplete() {
                doneLatch.countDown();
            }

            @Override
            public void onError(Throwable error) {
                errorHolder[0] = error;
                doneLatch.countDown();
            }
        });

        assertTrue(doneLatch.await(90, java.util.concurrent.TimeUnit.SECONDS), "流式解析 90 秒内未完成");
        assertNotNull(cardHolder[0], "未收到 question 题卡事件");
        assertTrue(errorHolder[0] == null, "流式模型报错: " + errorHolder[0]);
        assertTrue(tokens.length() > 10, "模型解析内容过短: " + tokens);
        assertTrue(cardHolder[0].contains("\"imagePageUrl\"") && cardHolder[0].contains("/exam/papers/"));

        String report = "题卡 JSON: " + cardHolder[0] + "\n\n完整流式解析:\n" + tokens;
        Files.writeString(Path.of("C:/Temp/e2e_reply.txt"), report, StandardCharsets.UTF_8);
        System.out.println("[E2E OK] 解析长度=" + tokens.length() + " 题卡已带 /exam/papers 题图链接");
    }
}

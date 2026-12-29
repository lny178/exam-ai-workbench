package com.lumen.exam.chat;

import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.UserMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 真实模型流式联通冒烟测试：仅在本机配置了 AGNES_API_KEY 时运行（不构建向量索引，几秒完成）。
 * 验证 langchain4j-open-ai 1.17.2 流式请求在当前 Agnes 网关下能收到 token 并正常完成。
 */
class AnswerStreamerOpenAiLiveTest {

    @Test
    @EnabledIfEnvironmentVariable(named = "AGNES_API_KEY", matches = ".+")
    void agnesStreamsTokensAndCompletes() throws Exception {
        ExamChatProperties props = new ExamChatProperties();
        props.setBaseUrl("https://api.agnes-ai.cn/v1");
        props.setApiKey(System.getenv("AGNES_API_KEY"));
        props.setModelName("agnes-3.0-flash");

        AnswerStreamer streamer = new AnswerStreamer.OpenAi(props);
        StringBuilder answer = new StringBuilder();
        AtomicReference<Throwable> error = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);

        streamer.stream(List.of(UserMessage.from("请只回复两个字：正常，不要任何其他内容。")),
                new AnswerStreamer.Callback() {
                    @Override
                    public void onToken(String token) {
                        answer.append(token);
                    }

                    @Override
                    public void onComplete() {
                        latch.countDown();
                    }

                    @Override
                    public void onError(Throwable e) {
                        error.set(e);
                        latch.countDown();
                    }
                });

        assertTrue(latch.await(60, TimeUnit.SECONDS), "模型 60 秒内未返回完成回调");
        assertTrue(error.get() == null, "模型调用报错: " + error.get());
        assertTrue(!answer.isEmpty(), "未收到任何流式 token");
        System.out.println("[Live Agnes] 收到流式回复: " + answer);
    }
}

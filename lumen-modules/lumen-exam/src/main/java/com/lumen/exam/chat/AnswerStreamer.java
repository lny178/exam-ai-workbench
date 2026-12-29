package com.lumen.exam.chat;

import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.openai.OpenAiStreamingChatModel;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 模型流式输出器：与 SSE 协议解耦，便于用假流做离线单元测试。
 */
public interface AnswerStreamer {

    void stream(List<ChatMessage> messages, Callback callback);

    interface Callback {
        void onToken(String token);

        void onComplete();

        void onError(Throwable error);
    }

    /** 基于 LangChain4j OpenAI 兼容客户端的生产实现（懒加载模型实例，避免无 key 时拖垮平台启动） */
    @Component
    class OpenAi implements AnswerStreamer {

        /** 连接被上游重置时的最大尝试次数（只有“一个 token 都还没吐”时才会重试，避免重复输出） */
        private static final int MAX_ATTEMPTS = 3;

        private final ExamChatProperties properties;
        private volatile StreamingChatModel model;

        public OpenAi(ExamChatProperties properties) {
            this.properties = properties;
        }

        @Override
        public void stream(List<ChatMessage> messages, Callback callback) {
            if (properties.getApiKey() == null || properties.getApiKey().isBlank()) {
                callback.onError(new IllegalStateException("未配置 exam.chat.api-key（请设置环境变量 AGNES_API_KEY 或 DEEPSEEK_API_KEY）"));
                return;
            }
            StreamingChatModel m = this.model;
            if (m == null) {
                synchronized (this) {
                    m = this.model;
                    if (m == null) {
                        m = OpenAiStreamingChatModel.builder()
                                .apiKey(properties.getApiKey())
                                .baseUrl(properties.getBaseUrl())
                                .modelName(properties.getModelName())
                                .timeout(Duration.ofSeconds(60))
                                .build();
                        this.model = m;
                    }
                }
            }
            attempt(m, messages, callback, 1);
        }

        /**
         * 单次流式请求。上游（免费额度或长连接空闲回收）偶发 Connection reset，
         * 只要还没吐出任何 token，就退避重试一次；已经输出内容则不再重试，避免前端出现重复段落。
         */
        private void attempt(StreamingChatModel model, List<ChatMessage> messages, Callback callback, int round) {
            AtomicBoolean received = new AtomicBoolean(false);
            StreamingChatResponseHandler handler = new StreamingChatResponseHandler() {
                @Override
                public void onPartialResponse(String partialResponse) {
                    if (partialResponse != null && !partialResponse.isEmpty()) {
                        received.set(true);
                        callback.onToken(partialResponse);
                    }
                }

                @Override
                public void onCompleteResponse(ChatResponse completeResponse) {
                    callback.onComplete();
                }

                @Override
                public void onError(Throwable error) {
                    fail(model, messages, callback, error, received, round);
                }
            };
            try {
                model.chat(ChatRequest.builder().messages(messages).build(), handler);
            } catch (RuntimeException e) {
                fail(model, messages, callback, e, received, round);
            }
        }

        private void fail(StreamingChatModel model, List<ChatMessage> messages, Callback callback,
                          Throwable error, AtomicBoolean received, int round) {
            System.out.println("[ExamChat] 模型流式调用失败（第 " + round + " 次）: " + error);
            boolean retryable = !received.get() && round < MAX_ATTEMPTS && isConnectionError(error);
            if (retryable) {
                try {
                    Thread.sleep(500L * round);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                attempt(model, messages, callback, round + 1);
                return;
            }
            callback.onError(error);
        }

        /** 连接类异常（Connection reset / 超时 / TLS 中断）才重试，鉴权、参数错误重试无意义 */
        private static boolean isConnectionError(Throwable error) {
            Throwable current = error;
            int guard = 0;
            while (current != null && guard++ < 8) {
                if (current instanceof java.net.SocketException
                        || current instanceof java.net.ConnectException
                        || current instanceof java.io.InterruptedIOException
                        || current instanceof javax.net.ssl.SSLException) {
                    return true;
                }
                if (current instanceof IOException) {
                    String msg = current.getMessage() == null ? "" : current.getMessage().toLowerCase();
                    if (msg.contains("reset") || msg.contains("closed") || msg.contains("timeout") || msg.contains("eof")) {
                        return true;
                    }
                }
                if (current.getCause() == current) {
                    break;
                }
                current = current.getCause();
            }
            return false;
        }
    }
}

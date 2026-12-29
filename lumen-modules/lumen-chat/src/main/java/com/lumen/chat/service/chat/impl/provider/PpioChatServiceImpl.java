package com.lumen.chat.service.chat.impl.provider;

import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.openai.OpenAiStreamingChatModel;
import com.lumen.common.chat.domain.dto.request.ChatRequest;
import com.lumen.common.chat.domain.vo.chat.ChatModelVo;
import com.lumen.chat.enums.ChatModeType;
import com.lumen.chat.observability.MyChatModelListener;
import com.lumen.chat.service.chat.AbstractChatService;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;

/** PPIO 的 OpenAI Chat Completions 兼容接入。 */
@Service
public class PpioChatServiceImpl implements AbstractChatService {

    @Override
    public StreamingChatModel buildStreamingChatModel(ChatModelVo config, ChatRequest request) {
        String baseUrl = normalizeBaseUrl(config.getApiHost());
        return OpenAiStreamingChatModel.builder()
            .baseUrl(baseUrl)
            .apiKey(config.getApiKey())
            .modelName(config.getModelName())
            .listeners(List.of(new MyChatModelListener()))
            .returnThinking(Boolean.TRUE.equals(request.getEnableThinking()))
            .timeout(Duration.ofMinutes(3))
            .build();
    }

    @Override
    public ChatModel buildChatModel(ChatModelVo config) {
        String baseUrl = normalizeBaseUrl(config.getApiHost());
        return OpenAiChatModel.builder()
            .baseUrl(baseUrl)
            .apiKey(config.getApiKey())
            .modelName(config.getModelName())
            .listeners(List.of(new MyChatModelListener()))
            .timeout(Duration.ofMinutes(3))
            .build();
    }

    private String normalizeBaseUrl(String apiHost) {
        if (apiHost == null) {
            return null;
        }
        String baseUrl = apiHost.replaceAll("/+$", "");
        return baseUrl.endsWith("/openai") ? baseUrl + "/v1" : baseUrl;
    }

    @Override
    public String getProviderName() {
        return ChatModeType.PPIO.getCode();
    }
}

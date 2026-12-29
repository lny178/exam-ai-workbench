package com.lumen.chat.service.chat.impl.provider;


import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.openai.OpenAiStreamingChatModel;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import com.lumen.common.chat.domain.dto.request.ChatRequest;
import com.lumen.common.chat.domain.vo.chat.ChatModelVo;
import com.lumen.chat.enums.ChatModeType;
import com.lumen.chat.observability.MyChatModelListener;
import com.lumen.chat.service.chat.AbstractChatService;
import com.lumen.chat.service.chat.impl.provider.atlas.AtlasDeadlineHttpClientBuilder;
import org.springframework.stereotype.Service;

import java.util.List;
import java.time.Duration;

/**
 * Atlas Cloud服务调用
 *
 * @date 2025/12/13
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class AtlaServiceImpl implements AbstractChatService {

    @Override
    public StreamingChatModel buildStreamingChatModel(ChatModelVo chatModelVo, ChatRequest chatRequest) {
        return OpenAiStreamingChatModel.builder()
                .httpClientBuilder(new AtlasDeadlineHttpClientBuilder())
                .baseUrl(chatModelVo.getApiHost())
                .apiKey(chatModelVo.getApiKey())
                .modelName(chatModelVo.getModelName())
                .timeout(Duration.ofMinutes(6))
                .maxTokens(16384)
                .reasoningEffort(chatRequest.getReasoningEffort())
                .customParameters(SeedThinkingParameters.forRequest(chatModelVo.getModelName(), chatRequest))
                .listeners(List.of(new MyChatModelListener()))
                .returnThinking(chatRequest.getEnableThinking())
                .build();
    }

    @Override
    public ChatModel buildChatModel(ChatModelVo chatModelVo) {
        return buildChatModel(chatModelVo, new ChatRequest());
    }

    @Override
    public ChatModel buildChatModel(ChatModelVo chatModelVo, ChatRequest request) {
        return OpenAiChatModel.builder()
            .baseUrl(chatModelVo.getApiHost())
            .apiKey(chatModelVo.getApiKey())
            .modelName(chatModelVo.getModelName())
            .timeout(Duration.ofMinutes(20))
            .maxRetries(0)
            .maxTokens(16384)
            .reasoningEffort(request.getReasoningEffort())
            .customParameters(SeedThinkingParameters.forRequest(chatModelVo.getModelName(), request))
            .build();
    }

    @Override
    public String getProviderName() {
        return ChatModeType.ATLAS.getCode();
    }

}

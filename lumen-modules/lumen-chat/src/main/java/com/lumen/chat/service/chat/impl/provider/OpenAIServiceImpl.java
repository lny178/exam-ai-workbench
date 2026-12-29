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
import com.lumen.chat.observability.ChatModelListenerProvider;
import com.lumen.chat.observability.MyChatModelListener;
import com.lumen.chat.service.chat.AbstractChatService;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;


/**
 * OPENAI服务调用
 *
 * @date 2025/12/13
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class OpenAIServiceImpl implements AbstractChatService {

    @Override
    public ChatModel buildChatModel(ChatModelVo config, ChatRequest request) {
        return OpenAiChatModel.builder()
            .baseUrl(config.getApiHost()).apiKey(config.getApiKey()).modelName(config.getModelName())
            .timeout(Duration.ofSeconds(120))
            .reasoningEffort(request.getReasoningEffort())
            .customParameters(SeedThinkingParameters.forRequest(config.getModelName(), request))
            .build();
    }

    @Override
    public StreamingChatModel buildStreamingChatModel(ChatModelVo chatModelVo,ChatRequest chatRequest) {
        return OpenAiStreamingChatModel.builder()
                .baseUrl(chatModelVo.getApiHost())
                .apiKey(chatModelVo.getApiKey())
                .modelName(chatModelVo.getModelName())
                .reasoningEffort(chatRequest.getReasoningEffort())
                .customParameters(SeedThinkingParameters.forRequest(chatModelVo.getModelName(), chatRequest))
                .timeout(Duration.ofMinutes(30))
                .listeners(List.of(new MyChatModelListener()))
                .returnThinking(chatRequest.getEnableThinking())
                .build();
    }

    @Override
    public String getProviderName() {
        return ChatModeType.OPEN_AI.getCode();
    }

}

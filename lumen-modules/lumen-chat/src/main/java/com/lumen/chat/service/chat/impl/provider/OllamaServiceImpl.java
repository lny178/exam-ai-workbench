package com.lumen.chat.service.chat.impl.provider;


import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.ollama.OllamaChatModel;
import dev.langchain4j.model.ollama.OllamaStreamingChatModel;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import com.lumen.common.chat.domain.dto.request.ChatRequest;
import com.lumen.common.chat.domain.vo.chat.ChatModelVo;
import com.lumen.chat.enums.ChatModeType;
import com.lumen.chat.observability.ChatModelListenerProvider;
import com.lumen.chat.observability.MyChatModelListener;
import com.lumen.chat.service.chat.AbstractChatService;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * OllamaAI服务调用
 *
 * @date 2025/12/13
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class OllamaServiceImpl implements AbstractChatService {

    private final ChatModelListenerProvider listenerProvider;

    @Override
    public StreamingChatModel buildStreamingChatModel(ChatModelVo chatModelVo, ChatRequest chatRequest) {
        boolean thinkingEnabled = Boolean.TRUE.equals(chatRequest.getEnableThinking());
        return OllamaStreamingChatModel.builder()
                .baseUrl(chatModelVo.getApiHost())
                .modelName(chatModelVo.getModelName())
                .listeners(List.of(new MyChatModelListener()))
                .think(thinkingEnabled)
                .returnThinking(thinkingEnabled)
                .build();
    }

    @Override
    public ChatModel buildChatModel(ChatModelVo chatModelVo) {
        return OllamaChatModel.builder()
            .baseUrl(chatModelVo.getApiHost())
            .modelName(chatModelVo.getModelName())
            .build();
    }

    @Override
    public String getProviderName() {
        return ChatModeType.OLLAMA.getCode();
    }
}

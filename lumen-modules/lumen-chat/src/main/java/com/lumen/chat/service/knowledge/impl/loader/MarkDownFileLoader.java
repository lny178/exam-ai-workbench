package com.lumen.chat.service.knowledge.impl.loader;

import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import com.lumen.chat.service.knowledge.ResourceLoader;
import com.lumen.chat.service.knowledge.DocumentSplitConfig;
import com.lumen.chat.service.knowledge.TextSplitter;
import com.lumen.common.core.exception.ServiceException;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;

@Component
@AllArgsConstructor
@Slf4j
public class MarkDownFileLoader implements ResourceLoader {
    private final TextSplitter textSplitter;

    @Override
    public String getContent(InputStream inputStream) {
        StringBuffer stringBuffer = new StringBuffer();
        try (InputStreamReader reader = new InputStreamReader(inputStream, StandardCharsets.UTF_8);
             BufferedReader bufferedReader = new BufferedReader(reader)) {
            String line;
            while ((line = bufferedReader.readLine()) != null) {
                stringBuffer.append(line).append("\n");
            }
        } catch (IOException e) {
            throw new ServiceException("读取 Markdown 文件失败", e);
        }
        return stringBuffer.toString();
    }

    @Override
    public List<String> getChunkList(String content, DocumentSplitConfig config) {
        return textSplitter.split(content, config);
    }
}

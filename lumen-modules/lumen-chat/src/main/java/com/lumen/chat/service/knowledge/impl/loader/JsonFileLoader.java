package com.lumen.chat.service.knowledge.impl.loader;

import com.lumen.chat.service.knowledge.ResourceLoader;
import com.lumen.chat.service.knowledge.DocumentSplitConfig;

import java.io.InputStream;
import java.util.List;

public class JsonFileLoader implements ResourceLoader {
    @Override
    public String getContent(InputStream inputStream) {
        return null;
    }

    @Override
    public List<String> getChunkList(String content, DocumentSplitConfig config) {
        return null;
    }
}

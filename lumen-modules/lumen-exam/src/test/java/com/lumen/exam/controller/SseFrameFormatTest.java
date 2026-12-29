package com.lumen.exam.controller;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter.DataWithMediaType;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 防止回归：SseEmitter builder 若先 data 后 name 会输出错误帧顺序（data 在 event 前），前端会识别错事件 */
class SseFrameFormatTest {

    @Test
    void namedEventBuilderPutsEventBeforeData() {
        SseEmitter.SseEventBuilder builder = SseEmitter.event();
        builder.name("question");
        builder.data("{\"no\":11}");
        List<DataWithMediaType> items = new ArrayList<>(builder.build());
        assertTrue(String.valueOf(items.get(0).getData()).startsWith("event:question"),
                "第一个分块必须以 event: 头开始而非 data:，否则前端识别事件类型错位");
        String allData = items.stream().map(i -> String.valueOf(i.getData()))
                .reduce("", String::concat);
        assertEquals("event:question\ndata:{\"no\":11}\n\n", allData);
    }
}

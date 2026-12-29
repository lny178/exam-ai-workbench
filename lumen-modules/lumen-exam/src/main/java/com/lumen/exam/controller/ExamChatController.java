package com.lumen.exam.controller;

import com.lumen.exam.chat.ExamChatProperties;
import com.lumen.exam.chat.ExamChatService;
import com.lumen.exam.knowledge.ExamKnowledgeIndex;
import com.lumen.exam.knowledge.ExamQuestionImporter;
import com.lumen.exam.knowledge.ExamQuestionRepository;
import com.lumen.exam.web.ExamClientKey;
import com.lumen.common.core.exception.ServiceException;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import cn.dev33.satoken.stp.StpUtil;
import jakarta.servlet.http.HttpServletRequest;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 高考模块对话与题库管理接口（挂载在 Lumen 后端 context-path=/ 下）：
 * <ul>
 *   <li>GET  /exam/chat?sessionId=1&amp;message=2026北京语文第11题  → SSE：question / paper / 默认 token / done / error</li>
 *   <li>GET  /exam/status                 → 当前题库来源、题数、页码覆盖与模型名</li>
 *   <li>POST /exam/knowledge/import       → 把内置 81 份 md 导入 MySQL 并刷新检索索引</li>
 *   <li>POST /exam/knowledge/reload       → 重新从当前数据源加载检索索引</li>
 * </ul>
 *
 * <p>该模块按业务要求对外免登录开放（官网/分享页的高考答疑），因此：
 * 会话记忆按访问者隔离（{@link ExamClientKey}），并由 {@code ExamRateLimitInterceptor} 做每 IP 限流。</p>
 */
@RestController
@RequestMapping("/exam")
@lombok.extern.slf4j.Slf4j
public class ExamChatController {

    private final ExamChatService chatService;
    private final ExamKnowledgeIndex knowledgeIndex;
    private final ExamQuestionImporter importer;
    private final ExamQuestionRepository repository;
    private final String modelName;
    private final long sseTimeoutMillis;

    public ExamChatController(ExamChatService chatService,
                              ExamKnowledgeIndex knowledgeIndex,
                              ExamQuestionImporter importer,
                              ExamQuestionRepository repository,
                              ExamChatProperties chatProperties) {
        this.chatService = chatService;
        this.knowledgeIndex = knowledgeIndex;
        this.importer = importer;
        this.repository = repository;
        this.modelName = chatProperties.getModelName();
        // 与 AnswerStreamer 的重试预算对齐，避免"服务端还在重试、连接已被自己掐断"
        this.sseTimeoutMillis = Math.max(60L, chatProperties.getSseTimeoutSeconds()) * 1000L;
    }

    @GetMapping(value = "/chat", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chat(HttpServletRequest request,
                           @RequestParam(required = false) String sessionId,
                           @RequestParam(required = false) Integer memoryId,
                           @RequestParam String message) {
        String sid = sessionId != null ? sessionId : (memoryId != null ? String.valueOf(memoryId) : "default");
        String clientKey = ExamClientKey.of(request);
        SseEmitter emitter = new SseEmitter(sseTimeoutMillis);
        try {
            chatService.chat(clientKey, sid, message, new ExamChatService.EventSink() {
                @Override
                public void onEvent(String eventName, String data) {
                    try {
                        // 注意顺序：必须先 name() 再 data()。SseEmitter 按 builder 调用顺序拼装输出，
                        // 若先 data 后 name 会输出 data 在前、event 在后，导致前端事件类型错位。
                        SseEmitter.SseEventBuilder builder = SseEmitter.event();
                        if (eventName != null && !eventName.isBlank()) {
                            builder.name(eventName);
                        }
                        builder.data(data);
                        emitter.send(builder);
                    } catch (Exception e) {
                        // 客户端已断开（刷新页面、切走标签、点了停止）：安静收尾即可。
                        // 这里若走 completeWithError，异常会再进一次全局异常处理器，而响应已是 text/event-stream，
                        // 只能打印 "No converter for R with preset Content-Type 'text/event-stream'" 这类无意义 ERROR。
                        log.debug("[ExamChat] SSE 连接已不可写，结束本次推送: {}", e.toString());
                        emitter.complete();
                    }
                }

                @Override
                public void onComplete() {
                    emitter.complete();
                }

                @Override
                public void onError(Throwable error) {
                    try {
                        emitter.send(SseEmitter.event().name("error")
                                .data(String.valueOf(error.getMessage()), MediaType.TEXT_PLAIN));
                    } catch (Exception ignored) {
                        // 连接已关闭时忽略二次发送异常
                    }
                    emitter.complete();
                }
            });
        } catch (Exception e) {
            emitter.completeWithError(e);
        }
        return emitter;
    }

    @GetMapping("/status")
    public Map<String, Object> status() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("knowledgeIndex", knowledgeIndex.status());
        map.put("dbPapers", repository.countPapers());
        map.put("dbQuestions", repository.countQuestions());
        map.put("model", modelName);
        return map;
    }

    @PostMapping("/knowledge/import")
    public Map<String, Object> importKnowledge() {
        requireAdmin();
        ExamQuestionImporter.ImportReport report = importer.importAll();
        knowledgeIndex.reload();
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("paperCount", report.paperCount());
        map.put("questionCount", report.questionCount());
        map.put("withPdfPageCount", report.withPdfPageCount());
        map.put("status", knowledgeIndex.status());
        return map;
    }

    @PostMapping("/knowledge/reload")
    public ExamKnowledgeIndex.Status reload() {
        requireAdmin();
        knowledgeIndex.reload();
        return knowledgeIndex.status();
    }

    /**
     * 知识库导入/重载会全量重写 exam_paper / exam_question 并重建向量索引，
     * 属于"一个人点错、所有人受影响"的运维动作，因此只允许管理员角色触发；
     * 这两个接口本身不在免登录放行名单里，所以走到这里一定有登录态。
     */
    private static void requireAdmin() {
        if (StpUtil.hasRole("admin") || StpUtil.hasRole("superadmin")) {
            return;
        }
        throw new ServiceException("仅管理员可执行知识库导入/重载");
    }
}

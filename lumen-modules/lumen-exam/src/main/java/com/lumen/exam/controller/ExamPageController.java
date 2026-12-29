package com.lumen.exam.controller;

import com.lumen.exam.chat.ExamChatService;
import com.lumen.exam.chat.ExamPageSolveService;
import com.lumen.exam.ocr.ExamPageOcrService;
import com.lumen.exam.ocr.ExtractResult;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 拍题判分整页解析接口：
 * POST /exam/page/solve  { "text": 识别出的整页文字, "year": "2017", "subject": "数学", "questionNos": [1..10] }
 * SSE 事件：paper_match（年份/科目/每题完整题卡与标准答案）+ 默认 token（整体分析 + 逐题解析）+ done/error。
 */
@RestController
@RequestMapping("/exam/page")
public class ExamPageController {

    private final ExamPageSolveService solveService;
    private final ExamPageOcrService ocrService;

    public ExamPageController(ExamPageSolveService solveService, ExamPageOcrService ocrService) {
        this.solveService = solveService;
        this.ocrService = ocrService;
    }

    @PostMapping(value = "/solve", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter solve(@RequestBody Map<String, Object> body) {
        String text = body.get("text") == null ? "" : String.valueOf(body.get("text"));
        String year = body.get("year") == null ? "" : String.valueOf(body.get("year"));
        String subject = body.get("subject") == null ? "" : String.valueOf(body.get("subject"));
        List<Integer> questionNos = parseQuestionNos(body.get("questionNos"));

        SseEmitter emitter = new SseEmitter(240_000L);
        try {
            solveService.solve(text, year, subject, questionNos, new ExamChatService.EventSink() {
                @Override
                public void onEvent(String eventName, String data) {
                    try {
                        // 注意顺序：必须先 name() 再 data()，否则 SseEmitter 会把 data 输出在 event 之前
                        SseEmitter.SseEventBuilder builder = SseEmitter.event();
                        if (eventName != null && !eventName.isBlank()) {
                            builder.name(eventName);
                        }
                        builder.data(data);
                        emitter.send(builder);
                    } catch (Exception e) {
                        // 客户端断开（关页面/停止生成）时安静收尾：响应已是 event-stream，
                        // 再走 completeWithError 只会让全局异常处理器打印无意义的转换失败日志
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

    /**
     * 本地 OCR 识别：图片 → 文字 + 年份 / 科目 / 题号。
     *
     * <p>给前端「先试本地 OCR，失败再走多模态大模型」用。这里返回普通 JSON 而不是 SSE，
     * 因为这是一次性短请求（单题约 4 秒），不需要流式；走 SSE 反而要处理连接管理。</p>
     */
    @PostMapping("/ocr")
    public Map<String, Object> ocr(@RequestBody Map<String, Object> body) {
        String image = body.get("image") == null ? "" : String.valueOf(body.get("image"));
        ExtractResult result = ocrService.extract(image);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", result.success());
        out.put("stem", result.stem());
        out.put("year", result.year());
        out.put("subject", result.subject());
        out.put("questionNos", result.questionNos());
        // 手写答案转成 [{no, answer}] 数组，前端可以直接塞进 recognition.studentAnswers
        List<Map<String, Object>> answers = new ArrayList<>();
        result.studentAnswers().forEach((no, answer) -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("no", no);
            item.put("answer", answer);
            answers.add(item);
        });
        out.put("studentAnswers", answers);
        out.put("elapsedMs", result.elapsedMs());
        out.put("error", result.error());
        return out;
    }

    private List<Integer> parseQuestionNos(Object raw) {
        List<Integer> out = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                try {
                    int no = Integer.parseInt(String.valueOf(item).trim());
                    if (no > 0) {
                        out.add(no);
                    }
                } catch (NumberFormatException ignored) {
                    // 忽略非数字题号
                }
            }
        }
        return out;
    }
}

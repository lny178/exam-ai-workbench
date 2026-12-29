package com.lumen.exam.ocr;

import java.util.List;

/**
 * OCR 识别结果。
 *
 * <p>success=false 表示「服务不可用 / 图片无法解码 / 没识别出文字」，
 * 调用方应据此降级回多模态大模型，而不是把错误抛给用户。</p>
 *
 * <p>lines 带坐标，是为了让 Java 侧能把孤立的手写答案字母（A/B/C/D）
 * 按位置归到对应的题号上——只靠 full_text 无法知道哪个字母属于哪道题。</p>
 */
public record OcrResult(boolean success, String fullText, int lineCount, List<OcrLine> lines,
                        long elapsedMs, String error) {

    public static OcrResult failure(String error) {
        return new OcrResult(false, "", 0, List.of(), 0L, error);
    }

    public static OcrResult ok(String fullText, int lineCount, List<OcrLine> lines, long elapsedMs) {
        return new OcrResult(true, fullText, lineCount, lines, elapsedMs, null);
    }
}

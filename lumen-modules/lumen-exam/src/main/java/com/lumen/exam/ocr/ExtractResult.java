package com.lumen.exam.ocr;

import java.util.List;
import java.util.Map;

/**
 * 拍题 OCR 结构化的结果：把纯文字里能确定的信息抽出来。
 *
 * <p>字段和前端 {@code ImageRecognition} 对齐，前端拿到后可以直接填进识别结果，
 * 跳过「调多模态模型看图」这一步。</p>
 *
 * <p>studentAnswers 是从 OCR 行里按位置推断出来的手写作答：
 * 学生写选择题答案通常就是一个字母，RapidOCR 对单个印刷/手写字母识别率不错
 * （实测楷体、行楷、黑体的 A/B/C/D 全部识别正确）。
 * 拿得到就自动判分；拿不到（空白卷或字迹太潦草）前端按 0 分记，用户可手动改。</p>
 */
public record ExtractResult(
        boolean success,
        String stem,
        String year,
        String subject,
        List<Integer> questionNos,
        Map<Integer, String> studentAnswers,
        long elapsedMs,
        String error) {

    public static ExtractResult failed(String error) {
        return new ExtractResult(false, "", "", "", List.of(), Map.of(), 0L, error);
    }

    public static ExtractResult ok(String stem, String year, String subject,
                                   List<Integer> questionNos, Map<Integer, String> studentAnswers,
                                   long elapsedMs) {
        return new ExtractResult(true, stem, year, subject, questionNos, studentAnswers, elapsedMs, null);
    }
}

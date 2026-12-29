package com.lumen.exam.ocr;

import java.util.List;

/**
 * OCR 识别出的一行文字，带位置信息。
 *
 * <p>坐标系以图片左上角为原点，四个点顺时针：左上、右上、右下、左下。
 * Java 侧靠 y 坐标把「孤立的学生答案字母」归到它上方最近的题号上。</p>
 */
public record OcrLine(String text, double score, List<List<Double>> box) {
}

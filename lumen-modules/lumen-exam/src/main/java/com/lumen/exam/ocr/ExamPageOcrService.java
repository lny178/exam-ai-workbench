package com.lumen.exam.ocr;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 拍题 OCR 前置服务：图片 → 文字 → 年份 / 科目 / 题号。
 *
 * <p>为什么要做这一步而不是把文字直接丢给大模型：现有链路是「前端调多模态模型看图，
 * 让模型输出 JSON（年份/科目/题号/题干）」。多模态每张图都要消耗 token 且要等模型响应，
 * 而年份/科目/题号这三样完全可以用正则从文字里确定性抽出来，
 * 于是把「看图」交给本地 OCR，把「结构化」留在 Java，模型只负责最后的解析讲解。</p>
 *
 * <p>注意 OCR 的已知短板：数学符号会丢（{@code M∩N} 识别成 {@code MN}，负号偶尔丢失）。
 * 所以这里的文字只用于「定位试卷」，真正判分的题干与标准答案一律从题库原文取，
 * 不依赖 OCR 的还原度。</p>
 */
@Service
public class ExamPageOcrService {

    private static final Logger log = LoggerFactory.getLogger(ExamPageOcrService.class);

    /** 年份：卷头一般写「2023北京高考真题」或「2023 年」 */
    private static final Pattern YEAR_PATTERN = Pattern.compile("(20\\d{2})\\s*年?");
    /** 科目：思想政治必须排在政治前面，否则「思想政治」会被截成「政治」 */
    private static final Pattern SUBJECT_PATTERN = Pattern.compile(
            "(思想政治|政治|数学|语文|英语|物理|化学|生物|历史|地理)");
    /** 行首题号：1. / 1、 / 1．。选项行（A. B.）不会命中 */
    private static final Pattern QUESTION_NO_PATTERN = Pattern.compile("^(\\d{1,2})\\s*[.、．]\\s*");
    /** 纯单字母行：学生手写答案最常见的形式（选项行一定带点和内容，不会命中） */
    private static final Pattern PURE_LETTER = Pattern.compile("^[A-Da-d]$");
    /** 题号 + 答案写在同一行，如「1. D」「2、B」，中间的「答案：」可有可无 */
    private static final Pattern NO_WITH_ANSWER = Pattern.compile(
            "^(\\d{1,2})\\s*[.、．]\\s*(?:答案)?\\s*[：:]?\\s*([A-Da-d])\\s*$");

    private static final int MAX_QUESTION_NO = 40;
    /** 手写答案的最低置信度：低于这个值的孤立字母当噪点丢弃 */
    private static final double MIN_ANSWER_SCORE = 0.5D;
    /** 允许的最大跳号：识别漏掉一两行还能续上；跳太多说明进了新板块（如「二、填空题」重新从 1 编号） */
    private static final int MAX_NO_GAP = 5;
    private static final int MAX_STEM_CHARS = 2000;

    private final OcrClient ocrClient;

    public ExamPageOcrService(OcrClient ocrClient) {
        this.ocrClient = ocrClient;
    }

    /**
     * 识别并结构化一张拍题图片。
     *
     * @param imageBase64 图片 base64（可带 data URL 前缀）
     * @return 失败时 {@code success=false}，调用方据此降级回多模态
     */
    public ExtractResult extract(String imageBase64) {
        OcrResult ocr = ocrClient.recognize(imageBase64);
        if (!ocr.success()) {
            return ExtractResult.failed(ocr.error());
        }
        String raw = normalizeKeepingLines(ocr.fullText());
        if (raw.isEmpty()) {
            return ExtractResult.failed("未识别出文字");
        }

        String year = firstMatch(YEAR_PATTERN, raw);
        String subject = firstMatch(SUBJECT_PATTERN, raw);
        List<Integer> questionNos = extractQuestionNos(raw);
        Map<Integer, String> studentAnswers = extractStudentAnswers(ocr.lines());

        // 题干给前端时压成一行，前端拿去做题区结构解析（如「一、选择题共 10 小题」）
        String stem = raw.replaceAll("\\s+", " ").trim();
        if (stem.length() > MAX_STEM_CHARS) {
            stem = stem.substring(0, MAX_STEM_CHARS);
        }

        log.info("OCR 结构化完成：年份={}，科目={}，题号 {} 个 {}，手写答案 {} 个 {}，题干 {} 字，耗时 {}ms",
                year, subject, questionNos.size(), questionNos,
                studentAnswers.size(), studentAnswers, stem.length(), ocr.elapsedMs());
        return ExtractResult.ok(stem, year, subject, questionNos, studentAnswers, ocr.elapsedMs());
    }

    /** 保留换行（题号判定依赖行首），只压掉行内多余空白 */
    private String normalizeKeepingLines(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replace("\r\n", "\n")
                .replace('\r', '\n')
                .replaceAll("[\\t\\x0B\\f]", " ")
                .replaceAll(" {2,}", " ")
                .replaceAll("\\n{2,}", "\n")
                .trim();
    }

    private String firstMatch(Pattern pattern, String text) {
        Matcher matcher = pattern.matcher(text);
        return matcher.find() ? matcher.group(1) : "";
    }

    /**
     * 从行首编号里抽题号，只保留严格递增的一条链。
     *
     * <p>为什么不能简单取全部数字：卷面里还有「（1）」「①」这类子问编号、
     * 以及页脚页码，全收进来会把题组范围撑爆，反而定位错卷。</p>
     */
    private List<Integer> extractQuestionNos(String text) {
        List<Integer> out = new ArrayList<>();
        int last = 0;
        for (String line : text.split("\n")) {
            Matcher matcher = QUESTION_NO_PATTERN.matcher(line.trim());
            if (!matcher.find()) {
                continue;
            }
            int no;
            try {
                no = Integer.parseInt(matcher.group(1));
            } catch (NumberFormatException ignored) {
                continue;
            }
            if (no <= last || no > MAX_QUESTION_NO || no - last > MAX_NO_GAP) {
                continue;
            }
            out.add(no);
            last = no;
        }
        return out;
    }

    /**
     * 从带坐标的行里推断学生的手写作答。
     *
     * <p>学生做选择题，答案就是一个字母，所以这里只处理 A—D 四种情况。按行的垂直位置
     * 从上往下扫，两条规则：</p>
     * <ol>
     *   <li>行本身是「1. D」这种题号与答案挨在一起的，直接归属；</li>
     *   <li>行是孤立单字母（学生写在题目下方、选项后面的那种），归属它上面最近的一道题。</li>
     * </ol>
     *
     * <p>为什么不担心把选项当成答案：选项行一定是「字母 + 小数点 + 选项内容」，
     * 不会命中「纯单字母」。只有 OCR 把选项拆到只剩一个字母时才会误判，
     * 那种情况用户可以在判分卡上手动改。</p>
     */
    private Map<Integer, String> extractStudentAnswers(List<OcrLine> lines) {
        if (lines == null || lines.isEmpty()) {
            return Map.of();
        }
        List<OcrLine> sorted = new ArrayList<>(lines);
        sorted.sort(Comparator.comparingDouble(this::centerY));

        Map<Integer, String> answers = new LinkedHashMap<>();
        int currentNo = 0;
        for (OcrLine line : sorted) {
            String text = line.text() == null ? "" : line.text().trim();
            if (text.isEmpty()) {
                continue;
            }
            // 规则一：题号和答案同一行
            Matcher merged = NO_WITH_ANSWER.matcher(text);
            if (merged.matches()) {
                int no = Integer.parseInt(merged.group(1));
                answers.putIfAbsent(no, merged.group(2).toUpperCase());
                currentNo = no;
                continue;
            }
            // 题号行：更新「当前正在看哪道题」
            Matcher noMatcher = QUESTION_NO_PATTERN.matcher(text);
            if (noMatcher.find()) {
                currentNo = Integer.parseInt(noMatcher.group(1));
                continue;
            }
            // 规则二：孤立单字母，归属最近一道题；置信度过低的不收，避免把噪点当答案
            if (currentNo > 0 && line.score() >= MIN_ANSWER_SCORE && PURE_LETTER.matcher(text).matches()) {
                answers.putIfAbsent(currentNo, text.toUpperCase());
            }
        }
        return answers;
    }

    /** 行的垂直中心，用来按阅读顺序从上往下扫 */
    private double centerY(OcrLine line) {
        if (line.box() == null || line.box().isEmpty()) {
            return 0D;
        }
        return line.box().stream()
                .mapToDouble(point -> point.size() > 1 ? point.get(1) : 0D)
                .average()
                .orElse(0D);
    }
}

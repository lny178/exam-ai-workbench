package com.lumen.exam.chat;

import com.lumen.exam.knowledge.ExamKnowledgeIndex;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 写作题（英语作文 / 书面表达）题型级定位。
 *
 * <p>背景：2017—2022 年英语卷的书面表达在原始 md 中多为「无题号」或「与单选题重号」，
 * 原按题号切分器会把它们漏掉或覆盖，导致 MySQL 题表查不到作文题；2023—2026 年作文固定为第 44 题，
 * 但「作文/书面表达」这类题型问法不会触发题号级检索，且整卷预算会截断卷尾作文。
 *
 * <p>本类只新增一条「题型 → 原文区段」通道，不改动原切片器、检索器与 MySQL 导入口径，
 * 产出符合 {@link com.lumen.exam.service.QuestionCard#parse(String)} 约定的单题定位文本，
 * 由原有题卡渲染与流式解析链路消费。
 */
@Component
public class ExamWritingResolver {

    private static final Pattern YEAR = Pattern.compile("(20\\d{2})");
    private static final Pattern WRITING_INTENT = Pattern.compile("作文|书面表达|写作|范文|应用文|情景作文|英文周记|回信|回邮件");
    private static final Pattern OTHER_SUBJECT = Pattern.compile("语文|数学|物理|化学|生物|历史|地理|政治|文综|理综");
    private static final Pattern ENGLISH = Pattern.compile("英语|英文|English", Pattern.CASE_INSENSITIVE);
    private static final Pattern ANSWER_MARKER = Pattern.compile(
            "^\\s*(?:【\\d+(?:[~～-]\\d+)?题答案】|【答案】|\\d+\\s*【答案】|英语（?北京卷）?参考答案|英语试题答案|参考答案|试题答案|参考答案与解析|答案与解析|【导语】).*$");
    private static final Pattern WRITING_NO = Pattern.compile(
            "(?m)^\\s*(\\d{1,2})\\s*[.．、]\\s*(?:[（(]\\s*\\d+\\s*分\\s*[)）])?\\s*(?:假设你是|假定你是|你的英国朋友|请根据|写一篇)");
    private static final Pattern PAGE_NOISE = Pattern.compile(
            "^\\s*(?:\\d+\\s*/\\s*\\d+|学科网（北京）股份有限公司|www\\.zxxk\\.com|\\s*_+\\s*|\\s*)$");
    private static final Pattern ESSAY_START = Pattern.compile("(?m)^\\s*(?:(?:【导语】|【答案】\\s*范文|范文|参考范文)[^\\n]*|Dear\\s+Jim[,，]?)");
    private static final Pattern OPEN_ANSWER_NOTE = Pattern.compile(
            "（开放题：原卷未附参考答案，请直接给出解题思路或写作要点）");

    private static final int MIN_YEAR = 2017;
    private static final int MAX_YEAR = 2026;
    private static final String NO_ANSWER = "（开放题：原卷未附参考答案，请直接给出解题思路或写作要点）";

    private final ExamKnowledgeIndex knowledgeIndex;

    public ExamWritingResolver(ExamKnowledgeIndex knowledgeIndex) {
        this.knowledgeIndex = knowledgeIndex;
    }

    /**
     * 识别到用户询问英语写作题时，返回「单题定位」文本；否则返回 null 交回原检索链路。
     */
    public String resolve(String input) {
        if (input == null || !WRITING_INTENT.matcher(input).find()) {
            return null;
        }
        // 非英语科目不接管，避免误伤语文作文等其他题型
        if (OTHER_SUBJECT.matcher(input).find() && !ENGLISH.matcher(input).find()) {
            return null;
        }
        Integer year = extractYear(input);
        if (year == null) {
            year = MAX_YEAR;
        }
        String fileName = year + "_北京_英语.md";
        String raw = knowledgeIndex.paperText(fileName);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String[] lines = raw.split("\\r?\\n", -1);

        // 跳过文档头部「真题与参考答案」元信息，定位题干区里的「书面表达」分节
        int writingStart = -1;
        for (int i = 30; i < lines.length; i++) {
            String line = lines[i].strip();
            if (line.contains("书面表达") && !line.contains("导语") && !line.contains("解析")
                    && !line.contains("常见问法")) {
                writingStart = i;
                break;
            }
        }
        if (writingStart < 0) {
            return null;
        }

        // 写作区段到紧随其后的答案区标记或文档尾部模板段为止
        int writingEnd = lines.length;
        for (int i = writingStart + 1; i < writingEnd; i++) {
            if (ANSWER_MARKER.matcher(lines[i]).matches() || lines[i].strip().startsWith("## 四、")) {
                writingEnd = i;
                break;
            }
        }
        // 「书面表达」下第一节通常是阅读表达（40—43 题），第二节才是大作文；只取第二节避免题干被阅读短文淹没
        int sectionTwo = -1;
        for (int i = writingStart + 1; i < writingEnd; i++) {
            if (lines[i].strip().startsWith("第二节")) {
                sectionTwo = i;
                break;
            }
        }
        int stemStart = sectionTwo >= 0 ? sectionTwo : writingStart;
        List<String> stemLines = cleanLines(lines, stemStart, writingEnd);
        if (stemLines.isEmpty()) {
            return null;
        }
        String stem = String.join("\n", stemLines).strip();
        if (stem.length() > 2400) {
            stem = stem.substring(0, 2400) + "…";
        }
        int no = detectQuestionNo(stem);
        String answer = extractModelEssay(lines, writingEnd);
        if (answer == null) {
            answer = NO_ANSWER;
        }
        if (OPEN_ANSWER_NOTE.matcher(answer).find()) {
            answer = NO_ANSWER;
        }

        return "【单题定位｜出处：" + fileName + "｜" + year + " 北京 英语｜第 " + no + " 题】\n"
                + "【题干】\n" + stem + "\n"
                + "【参考答案与解析】\n" + answer;
    }

    private static Integer extractYear(String input) {
        Matcher m = YEAR.matcher(input);
        while (m.find()) {
            int y = Integer.parseInt(m.group(1));
            if (y >= MIN_YEAR && y <= MAX_YEAR) {
                return y;
            }
        }
        return null;
    }

    private static int detectQuestionNo(String stem) {
        Matcher m = WRITING_NO.matcher(stem);
        if (m.find()) {
            int no = Integer.parseInt(m.group(1));
            if (no >= 1 && no <= 99) {
                return no;
            }
        }
        // 原卷书面表达未标号：0 表示题型卡，前端按「书面表达」展示
        return 0;
    }

    private static List<String> cleanLines(String[] lines, int from, int to) {
        List<String> out = new ArrayList<>();
        for (int i = from; i < to; i++) {
            String line = lines[i].strip();
            if (PAGE_NOISE.matcher(line).matches()) {
                continue;
            }
            out.add(line);
        }
        // 去掉尾部空行与答题卡说明后的冗余段
        int cut = out.size();
        for (int i = 0; i < out.size(); i++) {
            if (out.get(i).contains("请务必将作文写在答题卡指定区域内")) {
                cut = Math.min(out.size(), i + 2);
                break;
            }
        }
        return new ArrayList<>(out.subList(0, cut));
    }

    /** 从答案区抽取书面表达范文；没有范文时返回 null */
    private static String extractModelEssay(String[] lines, int answerLine) {
        int start = -1;
        // 先找写作题专属锚点，避免误取阅读理解的【导语】
        for (int i = answerLine; i < lines.length && start < 0; i++) {
            String line = lines[i].strip();
            if (line.contains("本篇书面表达属于应用文") || line.contains("范文")
                    || line.matches("^\\d+\\s*[.、．]\\s*【答案】.*$")) {
                start = i;
            }
        }
        if (start < 0) {
            for (int i = answerLine; i < lines.length; i++) {
                if (ESSAY_START.matcher(lines[i]).find()) {
                    start = i;
                    break;
                }
            }
        }
        if (start < 0) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        int englishLines = 0;
        for (int i = start; i < lines.length && sb.length() < 1500; i++) {
            String line = lines[i].strip();
            if (i > start && (line.matches("^\\s*##?\\s*.*$")
                    || line.matches("^\\s*[（(]?\\d{1,2}[)）]?\\s*[.、．]?\\s*[A-D]\\s*[.、．].*$")
                    || line.contains("【导语】") || line.contains("解析思路") || line.contains("常见问法"))) {
                break;
            }
            if (line.isEmpty()) {
                if (englishLines > 0) {
                    sb.append('\n');
                }
                continue;
            }
            // 只保留英文范文正文与开头中文「范文/参考范文」标注
            if (line.matches(".*[\\u4e00-\\u9fa5].*") && !line.matches("^\\s*(?:【导语】|【答案】\\s*范文|范文|参考范文).*$")) {
                if (englishLines > 0) {
                    break;
                }
                continue;
            }
            sb.append(line).append('\n');
            if (line.matches(".*[A-Za-z]{3,}.*")) {
                englishLines++;
            }
        }
        String text = sb.toString().strip();
        return text.length() >= 60 && englishLines >= 3 ? text : null;
    }
}

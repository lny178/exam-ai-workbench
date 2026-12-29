package com.lumen.exam.service;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 单题题卡：从「单题定位」检索结果中确定性解析出 出处 / 原文 / 题干 / 选项 / 答案，
 * 由后端直接下发给前端渲染，不再依赖大模型复述题目，保证原文完整、格式统一且没有免责废话。
 */
public class QuestionCard {

    private static final Pattern HEADER = Pattern.compile(
            "^【单题定位｜出处：([^｜\\n]+)｜(\\d{4}) 北京 ([^｜\\n]+?)｜第 (\\d+) 题】");
    private static final Pattern OPTION_MARK = Pattern.compile("(?<![A-Za-z0-9])([A-D])\\s*[.、．]\\s*");
    private static final Pattern LEADING_NO = Pattern.compile("^(?:\\d{1,2}\\s*[.、．]|[（(]\\d{1,2}[)）])\\s*");
    private static final Pattern ANSWER_LETTER = Pattern.compile(
            "^(?:\\d{1,2}\\s*[.、．]\\s*)?([A-D])(?![A-Za-z])");
    /** 详解型答案里的结论字母：「故选 A」「【答案】C」，取最后一个 */
    private static final Pattern INLINE_ANSWER_LETTER = Pattern.compile(
            "(?:【答案】\\s*|故选\\s*[:：]?\\s*)([A-D])(?![A-Za-z])");
    /** 下一题组的材料/作答引导行（如「2025年…读图，回答下面小题。」），不能并进上一题最后一个选项 */
    private static final Pattern NEXT_GROUP_LINE = Pattern.compile(
            "(?m)^.*(?:回答|完成)(?:下面|下列)?(?:小题|问题|要求).*$");

    private String source;
    private String year;
    private String subject;
    private int no;
    private String passage;
    private String stemText;
    private List<Option> options = new ArrayList<>();
    private String answer;
    private String answerLetter;
    /** 原卷题图页渲染地址（仅 figureStatus=PAGE 时有值） */
    private String imagePageUrl;
    /** 原卷 PDF 预览地址 */
    private String pdfUrl;
    /** 题图状态：PAGE=可展示原卷题图页；SOURCE_TEXT_ONLY=原卷为纯文本整理版无配图；NOT_FOUND=未定位到 */
    private String figureStatus;

    public record Option(String label, String text) {
    }

    /** 解析「单题定位」检索内容；不是单题定位（如兜底上下文、语义命中、整卷）时返回 null */
    public static QuestionCard parse(String content) {
        if (content == null) {
            return null;
        }
        String text = content.strip();
        // 未能精确对齐的兜底上下文不能当正常题卡渲染（否则选项/答案会错位）
        if (text.contains("按题号精确切分未完全对齐") || text.contains("请按题号核对")) {
            return null;
        }
        Matcher head = HEADER.matcher(text);
        if (!head.find()) {
            return null;
        }
        QuestionCard card = new QuestionCard();
        card.source = head.group(1).strip();
        card.year = head.group(2);
        card.subject = head.group(3).strip();
        card.no = Integer.parseInt(head.group(4));

        int stemIdx = text.indexOf("【题干】");
        int ansIdx = text.indexOf("【参考答案与解析】");
        if (stemIdx < 0) {
            return null;
        }
        String stemRaw = ansIdx > stemIdx
                ? text.substring(stemIdx + "【题干】".length(), ansIdx).strip()
                : text.substring(stemIdx + "【题干】".length()).strip();
        card.answer = ansIdx >= 0
                ? text.substring(ansIdx + "【参考答案与解析】".length()).strip()
                : "";

        String body = stemRaw;
        String passage = "";
        if (body.startsWith("【原文语境】")) {
            body = body.substring("【原文语境】".length()).strip();
            // 原文段落之后紧跟「N. A. …」选项行；找不到则整段都算原文
            Matcher optHead = Pattern.compile("(?m)^" + card.no + "\\s*[.、．]\\s*A\\s*[.、．]").matcher(body);
            int optStart = -1;
            while (optHead.find()) {
                optStart = optHead.start();
            }
            if (optStart > 0) {
                passage = body.substring(0, optStart).strip();
                body = body.substring(optStart).strip();
            } else {
                passage = body.strip();
                body = "";
            }
        }
        card.passage = passage.strip();
        parseStemAndOptions(card, body);
        parseAnswer(card);
        return card;
    }

    private static void parseStemAndOptions(QuestionCard card, String rawBody) {
        String body = rawBody.strip();
        if (!body.isEmpty()) {
            body = LEADING_NO.matcher(body).replaceFirst("");
        }
        // 按 A→B→C→D 顺序定位选项；任一缺失则视为无选项（简答/填空/作文题）
        Matcher m = OPTION_MARK.matcher(body);
        List<int[]> marks = new ArrayList<>();
        int expect = 'A';
        while (m.find() && marks.size() < 4) {
            if (m.group(1).charAt(0) == expect) {
                marks.add(new int[]{expect, m.start(), m.end()});
                expect++;
            }
        }
        if (marks.size() == 4) {
            String stem = body.substring(0, marks.get(0)[1]).strip();
            card.stemText = stem;
            for (int i = 0; i < 4; i++) {
                String label = String.valueOf((char) marks.get(i)[0]);
                int from = marks.get(i)[2];
                int to = i < 3 ? marks.get(i + 1)[1] : body.length();
                if (i == 3) {
                    // 最后一个选项后面可能紧跟下一题组的材料/引导语（如「2025年5月，一艘货轮…读图，回答下面小题。」），
                    // 题号抽取只看下一个行首题号，会把这段材料一起带进来，这里截断掉
                    Matcher nextGroup = NEXT_GROUP_LINE.matcher(body);
                    if (nextGroup.find(from) && nextGroup.start() > from) {
                        to = nextGroup.start();
                    }
                }
                String text = body.substring(from, to).replaceAll("\\s+", " ").strip();
                card.options.add(new Option(label, text));
            }
        } else {
            card.stemText = body;
        }
    }

    private static void parseAnswer(QuestionCard card) {
        String raw = card.answer == null ? "" : card.answer.strip();
        if (raw.isEmpty()) {
            card.answer = "";
            return;
        }
        String firstLine = raw.split("\n", 2)[0].strip();
        Matcher m = ANSWER_LETTER.matcher(firstLine);
        if (m.find()) {
            card.answerLetter = m.group(1);
            card.answer = m.group(1);
            return;
        }
        // 详解型答案（答案区给的是整段解析）：从「故选 A」「【答案】C」里取结论字母
        Matcher inline = INLINE_ANSWER_LETTER.matcher(raw);
        String last = null;
        while (inline.find()) {
            last = inline.group(1);
        }
        if (last != null) {
            card.answerLetter = last;
            card.answer = last;
            return;
        }
        card.answerLetter = null;
        card.answer = raw;
    }

    public String getSource() {
        return source;
    }

    public String getYear() {
        return year;
    }

    public String getSubject() {
        return subject;
    }

    public int getNo() {
        return no;
    }

    public String getPassage() {
        return passage;
    }

    public String getStemText() {
        return stemText;
    }

    public List<Option> getOptions() {
        return options;
    }

    public String getAnswer() {
        return answer;
    }

    public String getAnswerLetter() {
        return answerLetter;
    }

    public String getImagePageUrl() {
        return imagePageUrl;
    }

    public void setImagePageUrl(String imagePageUrl) {
        this.imagePageUrl = imagePageUrl;
    }

    public String getPdfUrl() {
        return pdfUrl;
    }

    public void setPdfUrl(String pdfUrl) {
        this.pdfUrl = pdfUrl;
    }

    public String getFigureStatus() {
        return figureStatus;
    }

    public void setFigureStatus(String figureStatus) {
        this.figureStatus = figureStatus;
    }
}

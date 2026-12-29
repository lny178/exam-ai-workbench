package com.lumen.exam.ai.rag;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 单份北京高考真题 Markdown 的解析器：把一份卷解析成「按题号可查的题目」。
 *
 * <p><b>职责边界</b>：只做试卷解析，不认识「用户问题」「年份/科目筛选」「向量检索」这些检索概念。
 * 入口与职责：
 * <ol>
 *   <li>{@link #ExamPaperParser(List)}：读取一份卷的行文本，统一确定题号风格（{@code 1.} 还是 {@code （1）}）与答案区起点；</li>
 *   <li>{@link #questionNumbers()}：列出卷内题号（行首题号 + 英语语法填空/七选五那种嵌在短文里的空号题号）；</li>
 *   <li>{@link #question(int)}：按题号取出「题干 + 答案」，内部按优先级依次尝试各类答案版式；</li>
 *   <li>{@link #hasQuestion(int)} / {@link #contextAround(int)} / {@link #answerTableContext(int)}：精确抽取失败时的兜底。</li>
 * </ol>
 *
 * <p>按题号精确检索（{@link BeijingExamKeywordContentRetriever}）与按题向量切片（{@link ExamQuestionSplitter}）
 * 共用本类，保证两条链路口径一致：题目怎么切、答案怎么取，全项目只有这一套规则。
 */
public final class ExamPaperParser {

    // ==================== 一、正则与常量 ====================

    /** 普通卷行首题号：9. / 9、/ 9．，负向前瞻排除 2025. 这类四位数 */
    private static final Pattern DOT_QUESTION_LINE_PATTERN =
            Pattern.compile("^\\s*(\\d{1,2})\\s*(?:[、．]|[.](?!\\d)|[.]\\d{4}(?!\\d))");
    /** 2019 OCR 卷行首题号：（9），仅在该卷被识别为括号题号风格时启用，避免把普通卷的小问编号（1）当大题号 */
    private static final Pattern BRACKET_QUESTION_LINE_PATTERN =
            Pattern.compile("^\\s*[（(]\\s*(\\d{1,2})\\s*[)）]");
    /**
     * 参考答案分隔行：兼容「参考答案」「答案与解析」「数学试题答案」「2020年北京高考真题答案」
     * 「数学（文）（北京卷）参考答案」等写法，排除标题行、元数据行、正文长句与下载广告。
     */
    private static final Pattern ANSWER_DIVIDER_PATTERN = Pattern.compile(
            "^(?!#|>)(?!.*(?:真题及|真题与|试题及|试题与|题及|PDF版下载|下载|答在答题卡|故选|故答案为|答案是|答案为))"
                    + ".{0,32}(?:答案|答案与解析|答案及解析|答案解析)\\s*$");
    /** 选择题答案表行内格式：如「9. D　10. B」或 2019 OCR 卷「（1）C （2）D」；兼容「【答案】1. B」 */
    private static final String ANSWER_TABLE_TEMPLATE =
            "(?:^|[\\s　】])%d\\.\\s*([A-G])(?=$|[\\s　])";
    /** 括号题号答案行内格式：仅在题干本身就是括号编号（如 2019 扫描卷）时启用，避免把小题号（1）当题号 */
    private static final String BRACKET_ANSWER_TABLE_TEMPLATE =
            "(?:^|[\\s　】])[（(]%d[)）]\\s*([A-G])(?=$|[\\s　])";
    /** 紧凑连写答案表：如 2026 历史「1.C2.B3.A4.D5.D…」（整行无空格） */
    private static final Pattern COMPACT_ANSWER_PATTERN =
            Pattern.compile("(?<![0-9])(\\d{1,2})\\s*[.、．]\\s*([A-D])(?![A-Za-z])");
    /** 区间连写答案：如 2024 历史「1-15.CBCAACDBBABDCCD」（题号范围 + 对应的字母串） */
    private static final Pattern RANGE_ANSWER_PATTERN = Pattern.compile(
            "(?<![0-9])(\\d{1,2})\\s*[-~—～至到]\\s*(\\d{1,2})\\s*[.、．:：]?\\s*([A-D]{2,})");
    /** 题号答案压缩成一行：如 2021 化学「题号1234567891011121314答案ABDBBCBCBDBBCD」 */
    private static final Pattern COMPRESSED_TABLE_PATTERN =
            Pattern.compile("^\\s*题号.*?答案\\s*([A-D]{5,})\\s*$");
    /** 单独成行的「题号．答案」：如 2022 英语「11．in」「12．to harm」 */
    private static final Pattern SINGLE_LINE_ANSWER =
            Pattern.compile("^\\s*(\\d{1,2})\\s*[.．、]\\s*(\\S.*)$");
    /** 行内题号+答案词：如 2021 英语「11．ideas  12．that  13．connects」（一行多题，答案词限定为英文/数字，避免误伤解析正文） */
    private static final Pattern INLINE_WORD_ANSWER =
            Pattern.compile("(?<![0-9A-Za-z])(\\d{1,2})\\s*[.．、]\\s*([A-Za-z0-9][A-Za-z0-9'’()./-]*)");
    /** 题干内嵌答案：如详解结尾「故选 A。」或题干后「【答案】C」 */
    private static final Pattern INLINE_ANSWER_PATTERN =
            Pattern.compile("(?:【答案】\\s*|故选\\s*[:：]?\\s*|答案\\s*(?:选|为)?\\s*[:：]?\\s*)([A-G])(?![A-Za-z])");
    /** 题组答案标题行：如 2026 英语「【1~10题答案】」、2024 语文「【6~10题答案】」 */
    private static final Pattern ANSWER_GROUP_PATTERN = Pattern.compile(
            "^\\s*【\\s*\\d{1,2}\\s*(?:[~～\\-—至到]\\s*\\d{1,2}\\s*)?题答案\\s*】\\s*$");
    /** 下一题组的材料导语（如「读图，回答下面小题」「据此完成下面小题」）：出现在本题区间内说明已是下一组的材料，必须截断 */
    private static final Pattern NEXT_GROUP_LEAD_PATTERN = Pattern.compile(
            ".*(?:回答下面小题|完成下面小题|回答下列问题|完成下列各题|回答下列各题|据此回答).*");
    /** 纯选项行尾部：形如「D. xxx」，用于识别完形填空的选项行 */
    private static final Pattern OPTION_TAIL_PATTERN = Pattern.compile("(?:^|[\\s　])D\\s*[.、．]");
    /** 大题/小节标题行：题干抽取遇到它即停止 */
    private static final Pattern SECTION_HEADING_PATTERN = Pattern.compile(
            "^\\s*(?:第[一二三四五六七八九十]+部分|第[一二三四五六七八九十]+节|第[一二三四五六七八九十]+大题|[一二三四五六七八九十]+、|参考答案\\s*$|答案与解析)");
    /** 行内答案对（用于识别「【答案】1. C 2. B 3. D」这种答案区起点） */
    private static final Pattern INLINE_ANSWER_PAIR = Pattern.compile("(?<![0-9])\\d{1,2}\\s*[.、．]\\s*[A-D]");
    /** 完形填空原文语境回填上限 */
    private static final int BLANK_CONTEXT_MAX = 2200;
    /** 宽松题号存在性检测：判断某数字是否作为题号出现在文档中（含括号、冒号、行内答案等形式） */
    private static final String QUESTION_PRESENT_TEMPLATE =
            "(?:(?:^|[\\s　])[（(]?%d[)）]?\\s*(?:[.、．:：]|【|\\s+[A-D](?=$|[\\s　]))"
                    + "|(?:^|[\\s　])[（(]%d[)）]\\s*[A-D]"
                    + "|第\\s*%d\\s*题)";
    // ==================== 二、字段与构造 ====================

    /** 去掉文件头元数据后的整卷文本行 */
    private final List<String> lines;

    /** 题号风格是否为「（1）」（仅 2019 OCR 扫描卷如此，普通卷正文里的（1）是小问编号） */
    private final boolean bracketNumbered;

    /** 答案区起始行；等于 lines.size() 表示整卷无独立答案区（答案内嵌在题中或压根没有） */
    private final int answerLine;

    public ExamPaperParser(List<String> lines) {
        this.lines = lines;
        this.bracketNumbered = detectBracketNumbered(lines);
        this.answerLine = findAnswerLine(lines, bracketNumbered);
    }

    /** 从 Markdown 原文解析一份卷（自动去掉文件头元数据行） */
    public static ExamPaperParser parse(String markdown) {
        return new ExamPaperParser(List.of(stripHeaderMetadata(markdown).split("\n", -1)));
    }

    public List<String> lines() {
        return lines;
    }

    public boolean isBracketNumbered() {
        return bracketNumbered;
    }

    public int answerLine() {
        return answerLine;
    }

    public int lineCount() {
        return lines.size();
    }

    // ==================== 三、静态工具 ====================

    /** 是否参考答案分隔行（如「参考答案」「答案与解析」「数学试题答案」） */
    public static boolean isAnswerDivider(String line) {
        return ANSWER_DIVIDER_PATTERN.matcher(line.strip()).matches();
    }

    /** 去掉文件头 `> 命名规范 / 卷库归属 / 质量评分 ...` 元数据行（第一个二级标题之前），避免混入打分与注入内容 */
    static String stripHeaderMetadata(String text) {
        StringBuilder sb = new StringBuilder(text.length());
        boolean bodyStarted = false;
        for (String line : text.split("\n", -1)) {
            String trimmed = line.strip();
            if (!bodyStarted && trimmed.startsWith("## ")) {
                bodyStarted = true;
            }
            if (!bodyStarted && trimmed.startsWith(">")) {
                continue;
            }
            sb.append(line).append('\n');
        }
        return sb.toString();
    }

    // ==================== 四、卷级查询 ====================

    /**
     * 卷内全部题号（按出现顺序）：
     * ① 题干区行首题号；
     * ② 英语语法填空/七选五等嵌在短文里的空号题号（须能在答案区查到该题号答案才算，避免把正文数字当题号）。
     */
    public List<Integer> questionNumbers() {
        Set<Integer> numbers = new LinkedHashSet<>();
        Pattern pattern = linePattern(bracketNumbered);
        for (int i = 0; i < answerLine; i++) {
            Matcher m = pattern.matcher(lines.get(i));
            if (m.find()) {
                int no = Integer.parseInt(m.group(1));
                if (no >= 1 && no <= 99) {
                    numbers.add(no);
                }
            }
        }
        // 个别卷混用题号风格：正文主体是 1.，个别题组写成（59）。
        // 以「题干区存在（N）行 + 答案区能取到该题答案」为条件补回，避免把普通卷的小问（1）误当大题号。
        if (!bracketNumbered) {
            for (int no = 1; no <= 99; no++) {
                if (numbers.contains(no) || !hasBracketQuestionLine(no)) {
                    continue;
                }
                if (hasAnswer(no, false)) {
                    numbers.add(no);
                }
            }
        }
        // 英语语篇里的空号题号（语法填空/七选五）：题号嵌在句子中或行尾，须能在答案区查到该题答案才算
        for (int no = 1; no <= 60; no++) {
            if (numbers.contains(no)) {
                continue;
            }
            if (findInlineBlankLine(0, answerLine, no) < 0) {
                continue;
            }
            if (hasAnswer(no, bracketNumbered)) {
                numbers.add(no);
            }
        }
        return new ArrayList<>(numbers);
    }

    /** 答案区能否取到该题答案（答案表或按题号详解），用于「混用题号」与「英语语篇空号」的认定 */
    private boolean hasAnswer(int no, boolean bracket) {
        return extractAnswerFromTable(Math.max(0, answerLine - 40), lines.size(), no, bracket) != null
                || extractNumberedSection(answerLine, lines.size(), no, bracket) != null
                || extractNumberedLetterAnswer(no) != null
                || extractSolutionHeadAnswer(no) != null;
    }

    /** 卷内是否存在该题号（宽松存在性：行首题号 + 文中空号），用于兜底判断「确实没有这道题」 */
    public boolean hasQuestion(int no) {
        if (findQuestionNumberLine(no) >= 0) {
            return true;
        }
        // 文中空号题号只在「答案区确实有该题答案」时才算存在，避免把正文里碰巧出现的数字当题号
        return findInlineBlankLine(0, answerLine, no) >= 0 && hasAnswer(no, bracketNumbered);
    }

    // ==================== 五、解析规则实现（由 question() 按优先级调用） ====================

    /** 在 [from, to) 行区间内按题号抽取完整一段，遇到下一个行首题号即停止 */
    private String extractNumberedSection(int from, int to, int no, boolean bracket) {
        Pattern pattern = linePattern(bracket);
        int start = -1;
        for (int i = from; i < to; i++) {
            Matcher m = pattern.matcher(lines.get(i));
            if (m.find() && Integer.parseInt(m.group(1)) == no) {
                start = i;
                break;
            }
        }
        if (start < 0) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        // 完形填空等题型：题号行只是四个选项，真正题干（含空句）在短文段落里，回填原文语境
        if (isOptionOnlyLine(lines.get(start), no)) {
            String context = findBlankContext(from, start, no);
            if (context != null) {
                sb.append("【原文语境】\n").append(context).append("\n\n");
            }
        }
        for (int i = start; i < to; i++) {
            String line = lines.get(i);
            if (i > start && pattern.matcher(line).find()) {
                break;
            }
            // 遇到下一大题/下一节标题（第二部分、第一节、一、…）或「参考答案」即停止，避免把后续大题串进题干
            if (i > start && isSectionHeading(line)) {
                break;
            }
            // 遇到下一题组的材料导语也停止，避免把下一题的材料（如「……读图，回答下面小题」）串进本题选项
            if (i > start && NEXT_GROUP_LEAD_PATTERN.matcher(line).find()) {
                break;
            }
            if (isNoiseLine(line)) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(line.stripTrailing());
            if (sb.length() > 6000) {
                break;
            }
        }
        String result = sb.toString().strip();
        return result.isEmpty() ? null : result;
    }

    /** 该题号行是否只是「N. A. … B. … C. … D. …」形式的四个选项（完形填空等） */
    private boolean isOptionOnlyLine(String line, int no) {
        String s = line.strip();
        boolean head = Pattern.compile("^" + no + "\\s*[.、．]\\s*A\\s*[.、．]").matcher(s).find();
        return head && OPTION_TAIL_PATTERN.matcher(s).find();
    }

    /**
     * 完形填空原文语境：在 [from, start) 段落中定位含空号 no 的正文段落，
     * 再向上、向下收集整篇短文（到说明行/选项行/标题行为止），保证「原文篇幅完整」。
     */
    private String findBlankContext(int from, int start, int no) {
        Pattern blankNo = Pattern.compile("(?<![0-9A-Za-z])" + no + "(?![0-9A-Za-z])");
        List<int[]> paras = new ArrayList<>();
        int pStart = -1;
        for (int i = from; i < start; i++) {
            String s = lines.get(i).strip();
            if (isNoiseLine(s)) {
                if (pStart >= 0) {
                    paras.add(new int[]{pStart, i});
                    pStart = -1;
                }
            } else if (pStart < 0) {
                pStart = i;
            }
        }
        if (pStart >= 0) {
            paras.add(new int[]{pStart, start});
        }
        int hit = -1;
        for (int p = paras.size() - 1; p >= 0; p--) {
            int[] para = paras.get(p);
            String text = joinParagraph(para[0], para[1]);
            if (isArticlePara(text) && blankNo.matcher(text).find()) {
                hit = p;
                break;
            }
        }
        if (hit < 0) {
            return null;
        }
        int lo = hit;
        int hi = hit;
        int chars = joinParagraph(paras.get(hit)[0], paras.get(hit)[1]).length();
        while (lo > 0) {
            String prev = joinParagraph(paras.get(lo - 1)[0], paras.get(lo - 1)[1]);
            if (!isArticlePara(prev) || chars + prev.length() > BLANK_CONTEXT_MAX) {
                break;
            }
            lo--;
            chars += prev.length();
        }
        while (hi + 1 < paras.size()) {
            String next = joinParagraph(paras.get(hi + 1)[0], paras.get(hi + 1)[1]);
            if (!isArticlePara(next) || chars + next.length() > BLANK_CONTEXT_MAX) {
                break;
            }
            hi++;
            chars += next.length();
        }
        StringBuilder sb = new StringBuilder();
        for (int p = lo; p <= hi; p++) {
            if (sb.length() > 0) {
                sb.append("\n\n");
            }
            sb.append(joinParagraph(paras.get(p)[0], paras.get(p)[1]));
        }
        return sb.toString().strip();
    }

    /** 是否为短文正文段落（排除选项行、答案行、题头/说明/标题行） */
    private boolean isArticlePara(String text) {
        String t = text.strip();
        if (t.length() < 12 || isOptionPara(t) || t.contains("【答案】")) {
            return false;
        }
        return !(t.contains("阅读下面") || t.contains("阅读下列") || t.contains("阅读短文")
                || t.contains("参考答案") || t.contains("知识运用") || t.contains("阅读理解")
                || t.contains("书面表达") || t.contains("试题") || t.contains("PDF版下载")
                || t.contains("高考直通车"));
    }

    private String joinParagraph(int from, int to) {
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < to; i++) {
            if (isNoiseLine(lines.get(i))) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(lines.get(i).strip());
        }
        return sb.toString().strip();
    }

    /** 整段是否为选项行（如「3. A. contented B. refreshing C. unsettled D. inclusive」） */
    private boolean isOptionPara(String text) {
        return text.strip().matches("(?s)^(?:\\d{1,2}\\s*[.、．]\\s*)?A\\s*[.、．].*");
    }

    private static Pattern linePattern(boolean bracket) {
        return bracket ? BRACKET_QUESTION_LINE_PATTERN : DOT_QUESTION_LINE_PATTERN;
    }

    /**
     * 判断题号风格：2019 OCR 卷用「（1）」作大题号，普通卷用「1.」，
     * 而普通卷正文的「（1）」多为大题内小问编号，不能当大题号，否则会切碎题干/误判答案区。
     */
    /** 粗略答案区起点：只认明确的题组标题/行内答案/分隔行，不依赖括号或点号风格判定 */
    private static int roughAnswerStart(List<String> lines) {
        for (int i = 0; i < lines.size(); i++) {
            if (ANSWER_GROUP_PATTERN.matcher(lines.get(i).strip()).matches()) {
                return i;
            }
        }
        for (int i = 0; i < lines.size(); i++) {
            String s = lines.get(i).strip();
            if (s.startsWith("【答案】") && INLINE_ANSWER_PAIR.matcher(s).results().count() >= 2) {
                return i;
            }
        }
        for (int i = 0; i < lines.size(); i++) {
            if (ANSWER_DIVIDER_PATTERN.matcher(lines.get(i).strip()).matches()) {
                return i;
            }
        }
        return lines.size();
    }

    private static boolean detectBracketNumbered(List<String> lines) {
        // 只在答案区之前统计，避免答案表里的「1. A」被当成点号题号，干扰括号风格判定
        int limit = roughAnswerStart(lines);
        int bracket = 0;
        int dot = 0;
        Set<Integer> bracketNos = new HashSet<>();
        for (int i = 0; i < limit; i++) {
            String line = lines.get(i);
            Matcher bm = BRACKET_QUESTION_LINE_PATTERN.matcher(line);
            if (bm.find()) {
                bracket++;
                bracketNos.add(Integer.parseInt(bm.group(1)));
            }
            if (DOT_QUESTION_LINE_PATTERN.matcher(line).find()) {
                dot++;
            }
        }
        return bracket >= 5 && bracketNos.size() >= 5 && bracket > dot * 2;
    }

    private String extractAnswerFromTable(int from, int to, int no, boolean bracket) {
        Pattern inline = Pattern.compile(String.format(ANSWER_TABLE_TEMPLATE, no));
        for (int i = from; i < to; i++) {
            Matcher m = inline.matcher(lines.get(i));
            if (m.find()) {
                return no + ". " + m.group(1);
            }
        }
        if (bracket) {
            Pattern brInline = Pattern.compile(String.format(BRACKET_ANSWER_TABLE_TEMPLATE, no));
            for (int i = from; i < to; i++) {
                Matcher m = brInline.matcher(lines.get(i));
                if (m.find()) {
                    return no + ". " + m.group(1);
                }
            }
        }
        // 紧凑连写答案表：一行内至少 3 组「题号.字母」才启用，避免误伤正文
        for (int i = from; i < to; i++) {
            String line = lines.get(i);
            if (line.length() > 200) {
                continue;
            }
            Matcher m = COMPACT_ANSWER_PATTERN.matcher(line);
            int hits = 0;
            String hit = null;
            while (m.find()) {
                hits++;
                if (Integer.parseInt(m.group(1)) == no) {
                    hit = m.group(2);
                }
            }
            if (hits >= 3 && hit != null) {
                return no + ". " + hit;
            }
        }
        // 区间连写答案：如「1-15.CBCAACDBBABDCCD」或同一行多组「1—5 BACAD  6—10 BBDBC」
        for (int i = from; i < to; i++) {
            Matcher m = RANGE_ANSWER_PATTERN.matcher(lines.get(i).trim());
            while (m.find()) {
                int a = Integer.parseInt(m.group(1));
                int b = Integer.parseInt(m.group(2));
                String letters = m.group(3);
                if (no >= a && no <= b && (no - a) < letters.length()) {
                    return no + ". " + letters.charAt(no - a);
                }
            }
        }
        // 题号答案压缩成一行：第 k 个字母对应题号 k（如 2021 化学）
        for (int i = from; i < to; i++) {
            Matcher m = COMPRESSED_TABLE_PATTERN.matcher(lines.get(i).trim());
            if (m.find()) {
                String letters = m.group(1);
                if (no >= 1 && no <= letters.length()) {
                    return no + ". " + letters.charAt(no - 1);
                }
            }
        }
        // 单独成行的「题号．答案」短行：如 2022 英语「11．in」「12．to harm」或「【答案】11. to rest」
        // 一行里有多个「题号．答案」的（如「9. who/that 10. meaningful」）交给后面的行内多题规则处理
        for (int i = from; i < to; i++) {
            String st = stripAnswerTag(lines.get(i));
            if (st.length() > 40 || st.contains("【") || containsCjk(st)
                    || countInlineAnswerPairs(st) >= 2) {
                continue;
            }
            Matcher m = SINGLE_LINE_ANSWER.matcher(st);
            if (m.matches() && Integer.parseInt(m.group(1)) == no) {
                return no + ". " + m.group(2).strip();
            }
        }
        // 行内多题答案：一行里至少 2 组「题号.答案词」，如「11．ideas  12．that」「35．F  36．B」「【答案】35. G 36. E …」；
        // 只认「行首是题号、整行无中文」的答案表行，防止把解析正文里的「x+1．由于…」当成答案
        for (int i = from; i < to; i++) {
            String line = stripAnswerTag(lines.get(i));
            if (line.length() > 400 || containsCjk(line)
                    || !line.matches("^\\s*\\d{1,2}\\s*[.．、].*")) {
                continue;
            }
            Matcher m = INLINE_WORD_ANSWER.matcher(line);
            int hits = 0;
            String hit = null;
            while (m.find()) {
                hits++;
                if (Integer.parseInt(m.group(1)) == no) {
                    hit = m.group(2);
                }
            }
            if (hits >= 2 && hit != null) {
                return no + ". " + hit;
            }
        }
        // 竖排答案表：连续题号（可从任意数起）→ 可选「答案」表头 → 同数量字母行（如 2020 历史、2024 地理）
        for (int i = from; i < to; i++) {
            String first = lines.get(i).strip();
            if (!first.matches("\\d{1,2}")) {
                continue;
            }
            int startNo = Integer.parseInt(first);
            int k = i;
            int n = 0;
            while (k < to && lines.get(k).strip().equals(String.valueOf(startNo + n))) {
                n++;
                k++;
            }
            if (n < 3) {
                continue;
            }
            int p = k;
            while (p < to && (lines.get(p).strip().isEmpty() || lines.get(p).strip().equals("答案")
                    || lines.get(p).strip().equals("题号"))) {
                p++;
            }
            List<String> letters = new ArrayList<>();
            while (p < to && letters.size() < n && lines.get(p).strip().matches("[A-G]")) {
                letters.add(lines.get(p).strip());
                p++;
            }
            if (letters.size() == n && no >= startNo && no < startNo + n) {
                return no + ". " + letters.get(no - startNo);
            }
        }
        // 纯字母答案块：连续多行每行若干字母（如 2020 生物 BCDBD / DCBAC / ABACB，按题号 1..N 顺序）
        List<String> letterRows = new ArrayList<>();
        boolean blockFound = false;
        for (int i = from; i < to; i++) {
            String s = lines.get(i).strip();
            if (s.matches("^[A-G]{3,12}$")) {
                blockFound = true;
                letterRows.add(s);
            } else if (blockFound) {
                break;
            }
        }
        if (!letterRows.isEmpty()) {
            String joined = String.join("", letterRows);
            if (joined.length() >= 5 && no >= 1 && no <= joined.length()) {
                return no + ". " + joined.charAt(no - 1);
            }
        }
        return null;
    }

    /** 在全文所有同题号段落里找内嵌答案（题内式详解卷，如 2024 化学的重复试题正文） */
    private String findInlineAnswerAnywhere(int no, boolean bracket) {
        Pattern p = linePattern(bracket);
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (isSectionHeading(line)) {
                continue;
            }
            Matcher m = p.matcher(line);
            if (m.find() && Integer.parseInt(m.group(1)) == no) {
                String seg = extractNumberedSection(i, lines.size(), no, bracket);
                String a = extractInlineAnswer(seg);
                if (a != null) {
                    return a;
                }
            }
        }
        return null;
    }

    private boolean isSectionHeading(String line) {
        return SECTION_HEADING_PATTERN.matcher(line.strip()).find();
    }

    /** 从题干/详解里提取内嵌答案（【答案】X 或 故选 X），取最后一个 */
    /**
     * 文中空号题号：英语语法填空/七选五等题号不位于行首，而是嵌在短文里。
     * 兼容：单独一行（11）、下划线挖空（____11____）、后接括号（11 (rest)）、
     * 多空格包围（diverse    11    (idea)）、空号后接大写单词（36 If ...）。
     */
    private int findInlineBlankLine(int from, int to, int no) {
        Pattern alone = Pattern.compile("^\\s*" + no + "\\s*$");
        Pattern paren = Pattern.compile("(?<![0-9A-Za-z])" + no + "\\s*[（(]");
        Pattern underscore = Pattern.compile("_+\\s*" + no + "\\s*_+");
        Pattern spaced = Pattern.compile("[\\s　]{2,}" + no + "[\\s　]{2,}");
        Pattern beforeCap = Pattern.compile("(?<![0-9A-Za-z])" + no + "\\s+[A-Z]");
        // 行内括号空号：七选五把空号写在句尾，如「…assessment of situations．（51）」
        Pattern inParen = Pattern.compile("[（(]\\s*" + no + "\\s*[)）]");
        for (int i = Math.max(0, from); i < to; i++) {
            String s = lines.get(i);
            if (s.isBlank() || isSectionHeading(s) || isNoiseLine(s)) {
                continue;
            }
            if (alone.matcher(s).matches() || paren.matcher(s).find() || underscore.matcher(s).find()
                    || spaced.matcher(s).find() || beforeCap.matcher(s).find() || inParen.matcher(s).find()) {
                return i;
            }
        }
        return findEnglishBlankLine(no);
    }

    /**
     * 英语语篇里的空号：题号直接写在句子中或行尾，如「is 13 could be guessed」「mastery. 35」。
     * 只对「英文语篇行」（含英文单词且无中文）生效，避免把中文正文里的数字误当题号。
     */
    private int findEnglishBlankLine(int no) {
        Pattern mid = Pattern.compile("(?<=[A-Za-z0-9,.?'\"”])\\s+" + no + "\\s+(?=[A-Za-z])");
        Pattern tail = Pattern.compile("(?<=[A-Za-z0-9,.?'\"”])\\s+" + no + "\\s*$");
        Pattern englishWord = Pattern.compile("[A-Za-z]{2,}");
        for (int i = 0; i < answerLine; i++) {
            String s = lines.get(i);
            // 英文语篇行可能夹带中文注释（如「moderation (适度)」），不能用「整行无中文」一刀切；
            // 空号两侧由正则限定为英文上下文，中文句子里的数字不会被匹配。
            if (s.length() < 6 || s.contains("【") || !englishWord.matcher(s).find()) {
                continue;
            }
            if (mid.matcher(s).find() || tail.matcher(s).find()) {
                return i;
            }
        }
        return -1;
    }

    /** 题干区是否存在行首为（N）的题号行（用于兼容混用题号的试卷） */
    private boolean hasBracketQuestionLine(int no) {
        Pattern p = Pattern.compile("^\\s*[（(]\\s*" + no + "\\s*[)）]");
        for (int i = 0; i < answerLine; i++) {
            if (p.matcher(lines.get(i)).find()) {
                return true;
            }
        }
        return false;
    }

    /**
     * 题号块的起始行下标（相对本解析器 lines）：与 {@link #questionNumbers()} 同一识别口径。
     * 供题库入库按「题块起始行」无损切分原文使用；找不到返回 -1。
     */
    public int questionStartLine(int no) {
        if (no < 1) {
            return -1;
        }
        Pattern pattern = linePattern(bracketNumbered);
        for (int i = 0; i < answerLine; i++) {
            Matcher m = pattern.matcher(lines.get(i));
            if (m.find() && Integer.parseInt(m.group(1)) == no) {
                return i;
            }
        }
        if (!bracketNumbered) {
            Pattern bp = Pattern.compile("^\\s*[（(]\\s*" + no + "\\s*[)）]");
            for (int i = 0; i < answerLine; i++) {
                if (bp.matcher(lines.get(i)).find() && hasAnswer(no, false)) {
                    return i;
                }
            }
        }
        int inline = findInlineBlankLine(0, answerLine, no);
        if (inline >= 0 && hasAnswer(no, bracketNumbered)) {
            return inline;
        }
        return -1;
    }

    /** 抽取文中空号所在的段落（向上/向下扩到空行或小节标题，限制行数防止串题） */
    private String extractInlineBlankStem(int hit, int from, int to) {
        int start = hit;
        while (start > from && hit - start < 6 && !lines.get(start - 1).isBlank()
                && !isSectionHeading(lines.get(start - 1))) {
            start--;
        }
        int end = hit + 1;
        while (end < to && end - hit < 14 && !lines.get(end).isBlank()
                && !isSectionHeading(lines.get(end))) {
            end++;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = start; i < end; i++) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(lines.get(i).stripTrailing());
        }
        String out = sb.toString().strip();
        return out.length() > 1500 ? out.substring(0, 1500) + "…" : out;
    }

    /** 单题抽取结果：题干与答案（检索与切片共用同一口径） */
    public record QuestionParts(String stem, String answer) {
    }

    /**
     * 统一单题抽取：题干取题目区；答案依次尝试
     * ① 答案表（含连写/区间/竖排）→ ② 题干内嵌（【答案】/故选）→ ③ 答案区按题号 → ④ 全文同题号段落内嵌答案。
     */
    public QuestionParts question(int no) {
        boolean bracket = bracketNumbered;
        String stem = extractNumberedSection(0, answerLine, no, bracket);
        if (stem == null && !bracket) {
            // 混用题号的题组：题干行写成（N）
            stem = extractNumberedSection(0, answerLine, no, true);
        }
        if (stem == null) {
            int hit = findInlineBlankLine(0, answerLine, no);
            if (hit >= 0 && hasAnswer(no, bracket)) {
                stem = extractInlineBlankStem(hit, 0, answerLine);
            }
        }
        String answer = extractAnswerFromTable(Math.max(0, answerLine - 40), lines.size(), no, bracket);
        if (answer == null && stem != null) {
            String inline = extractInlineAnswer(stem);
            if (inline != null) {
                answer = no + ". " + inline;
            }
        }
        if (answer == null) {
            // 答案区题号后直接跟单个字母：如「51．F．考查上下文…」
            answer = extractNumberedLetterAnswer(no);
        }
        if (answer == null) {
            // 答案区编号风格以答案区自身为准（题干括号、答案区点号详解时不能沿用题干风格）
            boolean ansBracket = answerAreaBracket(answerLine);
            for (boolean style : new boolean[]{ansBracket, !ansBracket}) {
                // 换风格兜底只在「与题干风格一致」时启用，避免把小题号（1）（2）当题号抓成答案
                if (style != ansBracket && style != bracket) {
                    continue;
                }
                String seg = extractNumberedSection(answerLine, lines.size(), no, style);
                if (seg != null) {
                    String in = extractInlineAnswer(seg);
                    answer = in != null ? no + ". " + in : seg;
                    break;
                }
            }
        }
        if (answer == null) {
            String inlineAny = findInlineAnswerAnywhere(no, bracket);
            if (inlineAny != null) {
                answer = no + ". " + inlineAny;
            }
        }
        if (answer == null) {
            answer = extractTaggedAnswer(no);
        }
        if (answer == null) {
            answer = extractParenAnswerBlock(answerLine, no);
        }
        if (answer == null) {
            answer = extractNumberTaggedAnswer(no);
        }
        if (answer == null && bracket) {
            answer = extractInlineBracketAnswer(answerLine, no);
        }
        if (answer == null) {
            answer = extractSolutionHeadAnswer(no);
        }
        // 解析写在题干块内的主观题（如化学「【解析】…【小问1详解】…」）：
        // 同一题号可能在「试题」「详解」两段各出现一次，扫描所有同号段落里的解析标记
        if (answer == null) {
            Pattern numLine = linePattern(bracket);
            for (int i = 0; i < lines.size() && answer == null; i++) {
                Matcher m = numLine.matcher(lines.get(i));
                if (!m.find() || Integer.parseInt(m.group(1)) != no) {
                    continue;
                }
                String seg = extractNumberedSection(i, lines.size(), no, bracket);
                if (seg == null) {
                    continue;
                }
                int cut = -1;
                for (String marker : new String[]{"【解析】", "【详解】", "【小问", "【分析】"}) {
                    int idx = seg.indexOf(marker);
                    if (idx > 0 && (cut < 0 || idx < cut)) {
                        cut = idx;
                    }
                }
                if (cut > 0) {
                    String analysis = seg.substring(cut).strip();
                    if (analysis.length() > 1800) {
                        analysis = analysis.substring(0, 1800) + "…";
                    }
                    answer = analysis;
                    if (stem == null) {
                        stem = seg.substring(0, cut).strip();
                    }
                }
            }
        }
        return new QuestionParts(stem, answer);
    }

    /** 答案区自身用的是括号题号还是点号题号：按 [answerLine, end) 内两种题号的唯一编号数取多者 */
    private boolean answerAreaBracket(int answerLine) {
        Set<Integer> bracketNos = new HashSet<>();
        Set<Integer> dotNos = new HashSet<>();
        for (int i = Math.max(0, answerLine); i < lines.size(); i++) {
            String line = lines.get(i);
            Matcher bm = BRACKET_QUESTION_LINE_PATTERN.matcher(line);
            if (bm.find()) {
                bracketNos.add(Integer.parseInt(bm.group(1)));
            }
            Matcher dm = DOT_QUESTION_LINE_PATTERN.matcher(line);
            if (dm.find()) {
                dotNos.add(Integer.parseInt(dm.group(1)));
            }
        }
        return bracketNos.size() > dotNos.size();
    }

    /** 标签式答案块：如语文卷的「【14题答案】」段（到下一个标签或大题标题为止） */
    private String extractTaggedAnswer(int no) {
        Pattern head = Pattern.compile("^\\s*【\\s*" + no + "\\s*题答案\\s*】\\s*$");
        Pattern anyHead = Pattern.compile("^\\s*【\\s*\\d{1,2}\\s*题答案\\s*】\\s*$");
        for (int i = 0; i < lines.size(); i++) {
            if (!head.matcher(lines.get(i).strip()).matches()) {
                continue;
            }
            StringBuilder sb = new StringBuilder();
            for (int j = i + 1; j < lines.size() && j < i + 30; j++) {
                String t = lines.get(j).strip();
                if (anyHead.matcher(t).matches() || isSectionHeading(t)) {
                    break;
                }
                if (!t.isEmpty()) {
                    sb.append(t).append('\n');
                }
            }
            String out = sb.toString().strip();
            if (!out.isEmpty()) {
                return out;
            }
        }
        return null;
    }

    /** 答案区题号后直接跟单个字母：如 2018 英语「51．F．考查上下文…」（避免把整段解析当成答案） */
    private String extractNumberedLetterAnswer(int no) {
        Pattern p = Pattern.compile("^\\s*" + no + "\\s*[.．、]\\s*([A-G])(?![A-Za-z])");
        for (int i = Math.max(0, answerLine); i < lines.size(); i++) {
            Matcher m = p.matcher(lines.get(i));
            if (m.find()) {
                return no + ". " + m.group(1);
            }
        }
        return null;
    }

    /** 详解块开头直接给答案：如 2017 英语「【解答】56．B．细节理解题…」 */
    private String extractSolutionHeadAnswer(int no) {
        Pattern p = Pattern.compile("^\\s*【解答】\\s*" + no + "\\s*[.．、]\\s*([A-G])(?![A-Za-z])");
        for (String line : lines) {
            Matcher m = p.matcher(line);
            if (m.find()) {
                return no + ". " + m.group(1);
            }
        }
        return null;
    }

    /** 同一行多个括号题号答案：如 2019 数学「（9）… （10）$0$  $-10$」，按括号题号切出对应答案 */
    private String extractInlineBracketAnswer(int from, int no) {
        Pattern p = Pattern.compile("[（(]\\s*" + no + "\\s*[)）]");
        Pattern next = Pattern.compile("[（(]\\s*\\d{1,2}\\s*[)）]");
        for (int i = Math.max(0, from); i < lines.size(); i++) {
            String s = lines.get(i);
            Matcher m = p.matcher(s);
            if (!m.find()) {
                continue;
            }
            int st = m.end();
            Matcher n = next.matcher(s);
            int end = s.length();
            while (n.find()) {
                if (n.start() >= st) {
                    end = n.start();
                    break;
                }
            }
            String v = s.substring(st, end).strip();
            if (!v.isEmpty()) {
                return no + ". " + v;
            }
        }
        return null;
    }

    /** 题号紧跟【答案】的答案块：如 2024 地理「16【答案】（1）…」（到下一个同格式题号块为止） */
    private String extractNumberTaggedAnswer(int no) {
        Pattern head = Pattern.compile("^\\s*" + no + "\\s*【答案】");
        Pattern anyHead = Pattern.compile("^\\s*(\\d{1,2})\\s*【答案】");
        for (int i = 0; i < lines.size(); i++) {
            if (!head.matcher(lines.get(i)).find()) {
                continue;
            }
            StringBuilder sb = new StringBuilder();
            for (int j = i; j < lines.size() && j < i + 30; j++) {
                String t = lines.get(j).strip();
                if (j > i) {
                    Matcher m = anyHead.matcher(t);
                    if (m.find() && Integer.parseInt(m.group(1)) != no) {
                        break;
                    }
                    if (isSectionHeading(t)) {
                        break;
                    }
                }
                if (!t.isEmpty()) {
                    sb.append(t).append('\n');
                }
            }
            String out = sb.toString().strip();
            if (!out.isEmpty()) {
                return out;
            }
        }
        return null;
    }

    /** 大题式答案块：如 2021 化学「15（1） ① …」段（到下一题号大题块为止） */
    private String extractParenAnswerBlock(int from, int no) {
        Pattern head = Pattern.compile("^\\s*" + no + "\\s*(?:[（(].*)?$");
        Pattern anyHead = Pattern.compile("^\\s*(\\d{1,2})\\s*(?:[（(].*)?$");
        for (int i = Math.max(0, from); i < lines.size(); i++) {
            if (!head.matcher(lines.get(i)).find()) {
                continue;
            }
            StringBuilder sb = new StringBuilder();
            for (int j = i; j < lines.size() && j < i + 30; j++) {
                String t = lines.get(j).strip();
                if (j > i) {
                    Matcher m = anyHead.matcher(t);
                    if (m.find() && Integer.parseInt(m.group(1)) != no) {
                        break;
                    }
                    if (isSectionHeading(t)) {
                        break;
                    }
                }
                if (!t.isEmpty()) {
                    sb.append(t).append('\n');
                }
            }
            String out = sb.toString().strip();
            if (!out.isEmpty()) {
                return out;
            }
        }
        return null;
    }

    /** 统计一行里「题号．答案词」的对数，用于区分「单题答案」与「一行多题答案」 */
    private static int countInlineAnswerPairs(String line) {
        Matcher m = INLINE_WORD_ANSWER.matcher(line);
        int n = 0;
        while (m.find()) {
            n++;
        }
        return n;
    }

    /** 是否含中文字符（用于区分「英文答案表行」与「中文解析正文」） */
    private static boolean containsCjk(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '\u4e00' && c <= '\u9fff') {
                return true;
            }
        }
        return false;
    }

    /** 去掉行首的【答案】/答案：/参考答案：等前缀，方便后续按题号匹配 */
    private static String stripAnswerTag(String raw) {
        String s = raw.strip();
        if (s.startsWith("【答案】")) {
            return s.substring(4).strip();
        }
        for (String pre : new String[]{"参考答案：", "参考答案:", "答案：", "答案:"}) {
            if (s.startsWith(pre)) {
                return s.substring(pre.length()).strip();
            }
        }
        return s;
    }

    private String extractInlineAnswer(String stem) {
        if (stem == null) {
            return null;
        }
        Matcher m = INLINE_ANSWER_PATTERN.matcher(stem);
        String last = null;
        while (m.find()) {
            last = m.group(1);
        }
        return last;
    }

    /** 宽松题号存在性扫描：兼容 (9)、（9）D、9：、9【答案】、第9题等非标准写法 */
    private int findQuestionNumberLine(int no) {
        Pattern p = Pattern.compile(String.format(QUESTION_PRESENT_TEMPLATE, no, no, no));
        for (int i = 0; i < lines.size(); i++) {
            if (p.matcher(lines.get(i)).find()) {
                return i;
            }
        }
        return -1;
    }

    /** 按宽松题号位置抽取附近上下文，遇到下一个不同题号行停止 */
    public String contextAround(int no) {
        int hit = findQuestionNumberLine(no);
        if (hit < 0) {
            return null;
        }
        Pattern pattern = linePattern(bracketNumbered);
        int end = Math.min(lines.size(), hit + 60);
        for (int i = hit + 1; i < end; i++) {
            Matcher m = pattern.matcher(lines.get(i));
            if (m.find() && Integer.parseInt(m.group(1)) != no) {
                end = i;
                break;
            }
        }
        return joinLines(Math.max(0, hit - 2), end);
    }

    /** 纯字母选择题答案表兜底：如 2020 生物的「BCDBD / DCBAC / ABACB」 */
    public String answerTableContext(int no) {
        if (no > 20) {
            return null;
        }
        int from = Math.max(0, answerLine - 40);
        int to = Math.min(lines.size(), answerLine + 40);
        Pattern table = Pattern.compile("^[A-D]{4,}\\s*$");
        List<String> rows = new ArrayList<>();
        for (int i = from; i < to; i++) {
            String s = lines.get(i).strip();
            if (table.matcher(s).matches()) {
                rows.add(s);
                if (rows.size() >= 3) {
                    break;
                }
            } else if (!rows.isEmpty()) {
                break;
            }
        }
        if (rows.isEmpty()) {
            return null;
        }
        return String.join(" / ", rows) + "（选择题答案表，按题号顺序对应，请核对第 " + no + " 题）";
    }

    public String joinLines(int from, int to) {
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < to; i++) {
            String line = lines.get(i);
            if (isNoiseLine(line)) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(line.stripTrailing());
            if (sb.length() > 6000) {
                break;
            }
        }
        return sb.toString().strip();
    }

    public static boolean isNoiseLine(String line) {
        String s = line.strip();
        return s.isEmpty()
                || s.contains("http://") || s.contains("https://")
                || s.contains("下载高考直通车") || s.contains("仅展示前 2 页");
    }

    private static int findAnswerLine(List<String> lines, boolean bracket) {
        for (int i = 0; i < lines.size(); i++) {
            if (ANSWER_GROUP_PATTERN.matcher(lines.get(i).strip()).matches()) {
                return i;
            }
        }
        // 行首「【答案】1. C 2. B 3. D…」一行多题答案：作为答案区起点（如 2024 英语）
        for (int i = 0; i < lines.size(); i++) {
            String s = lines.get(i).strip();
            if (s.startsWith("【答案】") && INLINE_ANSWER_PAIR.matcher(s).results().count() >= 2) {
                return i;
            }
        }
        for (int i = 0; i < lines.size(); i++) {
            if (ANSWER_DIVIDER_PATTERN.matcher(lines.get(i).strip()).matches()) {
                return i;
            }
        }
        // 少数卷（如 2024 数学/物理、2020 生物）答案区没有独立分隔行：
        // 题干与答案会各出现一次相同题号，按「多次重复出现的行首题号」定位答案区起点。
        Pattern pattern = linePattern(bracket);
        java.util.Map<Integer, Integer> firstSeen = new java.util.HashMap<>();
        List<Integer> repeats = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            Matcher m = pattern.matcher(lines.get(i));
            if (!m.find()) {
                continue;
            }
            int no = Integer.parseInt(m.group(1));
            Integer first = firstSeen.get(no);
            if (first == null) {
                firstSeen.put(no, i);
            } else if (i - first > 20) {
                repeats.add(i);
            }
        }
        // 只有「绝大多数题号都重复出现」才认为是真正的答案区（否则可能只是个别题号被引用）
        boolean hasLetterTable = false;
        for (String line : lines) {
            if (line.strip().matches("^[A-D]{4,}$")) {
                hasLetterTable = true;
                break;
            }
        }
        if (repeats.size() >= 2 && (repeats.size() * 2 >= firstSeen.size() || hasLetterTable)) {
            return repeats.stream().min(Integer::compareTo).orElse(lines.size());
        }
        return lines.size();
    }
}

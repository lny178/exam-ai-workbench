package com.lumen.exam.ai.rag;

import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.query.Query;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 检索器评测问句集（免 API：不启动 Spring、不调用大模型，只验证「知识扫描是否命中预期文档」）。
 *
 * <p>覆盖 6 类场景：精确试卷、单题答案、新高考前单科归并、年份区间（近五年）、
 * 非北京省份 / 超范围年份 / 年份科目组合不存在等边界、无年份科目索要试卷的引导。
 * 改动检索器或知识库后先跑本测试，再端到端验证。
 */
class BeijingExamKeywordContentRetrieverTest {

    private static BeijingExamKeywordContentRetriever retriever;

    @BeforeAll
    static void setUp() {
        retriever = new BeijingExamKeywordContentRetriever(Path.of("src/main/resources/docs"));
    }

    private List<Content> retrieve(String q) {
        return retriever.retrieve(Query.from(q));
    }

    private List<String> sources(List<Content> contents) {
        return contents.stream()
                .map(c -> c.textSegment().metadata().getString("file_name"))
                .distinct()
                .toList();
    }

    @Test
    @DisplayName("精确试卷：2025 北京数学试卷 → 整卷注入 2025_北京_数学.md，且文件头元数据已剥离")
    void exactPaper() {
        List<Content> contents = retrieve("2025 北京数学试卷");
        assertFalse(contents.isEmpty());
        assertEquals(List.of("2025_北京_数学.md"), sources(contents));
        assertTrue(contents.get(0).textSegment().text().contains("# 2025 年 北京卷 数学"));
        assertTrue(contents.stream().noneMatch(c -> c.textSegment().text().contains("质量评分")),
                "文件头元数据（质量评分等）不应注入模型");
    }

    @Test
    @DisplayName("单题答案：2025 北京数学第3题答案 → 2025_北京_数学.md")
    void singleQuestionMath() {
        assertEquals(List.of("2025_北京_数学.md"), sources(retrieve("2025 北京数学第3题答案")));
    }

    @Test
    @DisplayName("单题答案：2023 北京物理选择题答案 → 2023_北京_物理.md")
    void singleQuestionPhysics() {
        assertEquals(List.of("2023_北京_物理.md"), sources(retrieve("2023 北京物理选择题答案")));
    }

    @Test
    @DisplayName("单题答案：2024 北京历史材料题答案 → 2024_北京_历史.md")
    void singleQuestionHistory() {
        assertEquals(List.of("2024_北京_历史.md"), sources(retrieve("2024 北京 历史 材料题 答案")));
    }

    @Test
    @DisplayName("新高考前单科：2018 北京物理 → 归并命中 2018_北京_理综.md")
    void oldGaokaoScienceMapsToComprehensive() {
        List<Content> contents = retrieve("2018 北京物理实验题");
        assertEquals(List.of("2018_北京_理综.md"), sources(contents));
    }

    @Test
    @DisplayName("新高考前单科：2017 北京历史 → 归并命中 2017_北京_文综.md")
    void oldGaokaoArtsMapsToComprehensive() {
        List<Content> contents = retrieve("2017 北京历史 材料题 答案");
        assertEquals(List.of("2017_北京_文综.md"), sources(contents));
    }

    @Test
    @DisplayName("非北京省份：2025 上海数学试卷 → 明确未收录，不误命中北京卷")
    void otherProvinceNotMatched() {
        List<Content> contents = retrieve("2025 上海数学试卷");
        assertEquals(1, contents.size());
        String text = contents.get(0).textSegment().text();
        assertTrue(text.contains("北京卷"));
        assertTrue(text.contains("上海"));
        assertTrue(text.contains("未收录") || text.contains("无法确认"));
    }

    @Test
    @DisplayName("年份超出收录范围：2016 北京数学试卷 → 明确未收录（2017—2026）")
    void yearOutOfRange() {
        List<Content> contents = retrieve("2016 北京数学试卷");
        assertEquals(1, contents.size());
        String text = contents.get(0).textSegment().text();
        assertTrue(text.contains("2017—2026"));
        assertTrue(text.contains("2016"));
    }

    @Test
    @DisplayName("年份+科目组合不存在：2024 北京文综 → 给出该年实际收录科目")
    void yearSubjectComboNotFound() {
        List<Content> contents = retrieve("2024 北京文综试卷");
        assertEquals(1, contents.size());
        String text = contents.get(0).textSegment().text();
        assertTrue(text.contains("2024"));
        assertTrue(text.contains("未找到") || text.contains("无法确认"));
    }

    @Test
    @DisplayName("近五年：解析为 2022—2026 年份过滤，命中来源都在近五年内")
    void recentFiveYearsFilter() {
        List<Content> contents = retrieve("北京卷近五年函数与导数有哪些常见考法？");
        assertFalse(contents.isEmpty());
        int now = Math.min(java.time.LocalDate.now().getYear(), BeijingExamKeywordContentRetriever.MAX_YEAR_VALUE);
        for (Content c : contents) {
            String fileName = c.textSegment().metadata().getString("file_name");
            int year = Integer.parseInt(fileName.substring(0, 4));
            assertTrue(year >= now - 4 && year <= now, "命中来源年份应在近五年内: " + fileName);
        }
    }

    @Test
    @DisplayName("索要试卷但未指定年份科目：给我一个高考试卷 → 返回收录范围引导而非随机片段")
    void paperWithoutYearOrSubjectReturnsScopeGuide() {
        List<Content> contents = retrieve("给我一个高考试卷");
        assertEquals(1, contents.size());
        String text = contents.get(0).textSegment().text();
        assertTrue(text.contains("2017—2026"));
        assertTrue(text.contains("语文"));
    }

    @Test
    @DisplayName("题号级定位：2025 北京数学第9题 → 只返回单题题干与【答案】B，不整卷注入")
    void singleQuestionNoExtractsStemAndAnswer() {
        List<Content> contents = retrieve("2025 北京数学第9题答案");
        assertEquals(List.of("2025_北京_数学.md"), sources(contents));
        String text = contents.get(0).textSegment().text();
        assertTrue(text.contains("【单题定位"));
        assertTrue(text.contains("【题干】"));
        assertTrue(text.contains("人工智能大语言模型"));
        assertTrue(text.contains("9. B"), "应给出第 9 题答案 B");
        assertFalse(text.contains("10. 已知平面直角坐标系"), "不应混入相邻题目");
    }

    @Test
    @DisplayName("答案表兜底：2019 北京理综第9题 → 从选择题答案表提取 9. D")
    void singleQuestionNoFromAnswerTable() {
        List<Content> contents = retrieve("2019 北京理综第9题答案");
        assertEquals(List.of("2019_北京_理综.md"), sources(contents));
        String text = contents.get(0).textSegment().text();
        assertTrue(text.contains("【题干】"));
        assertTrue(text.contains("9. D"), "应从答案表提取第 9 题答案 D");
    }

    @Test
    @DisplayName("长卷答案不被截断：2023 北京数学试卷 → 注入内容包含后半段参考答案")
    void longPaperIncludesAnswerSection() {
        List<Content> contents = retrieve("2023 北京数学试卷");
        assertEquals(List.of("2023_北京_数学.md"), sources(contents));
        String joined = String.join("\n", contents.stream().map(c -> c.textSegment().text()).toList());
        assertTrue(joined.contains("参考答案"), "答案区必须进入上下文");
        assertTrue(joined.contains("【答案】"), "逐题答案必须进入上下文");
        int totalChars = joined.length();
        assertTrue(totalChars > 8000 && totalChars < 40000, "注入量应受字符预算约束，实际=" + totalChars);
    }

    @Test
    @DisplayName("证据不足拒答：题库中确实没有的题号 → 明确说明禁止推测")
    void missingQuestionAnswerReturnsRefusal() {
        List<Content> contents = retrieve("2025 北京数学第99题答案");
        assertEquals(1, contents.size());
        String text = contents.get(0).textSegment().text();
        assertTrue(text.contains("未标注") || text.contains("未能定位"));
        assertTrue(text.contains("禁止推测") || text.contains("请对照 PDF"));
    }

    @Test
    @DisplayName("答案区标题非标准：2017 数学文第9题（数学试题答案 + 9.【分析】）不得误报找不到")
    void nonStandardAnswerDivider2017() {
        List<Content> contents = retrieve("2017 北京数学文第9题答案");
        assertEquals(List.of("2017_北京_数学文.md"), sources(contents));
        String text = contents.get(0).textSegment().text();
        assertFalse(text.contains("未能定位") || text.contains("题库中未标注"), "题库有答案却报找不到/未标注");
        assertTrue(text.contains("【题干】") && text.contains("【参考答案与解析】"));
        assertTrue(text.contains("【分析】") || text.contains("sinβ"));
    }

    @Test
    @DisplayName("无答案分隔行：2024 物理第9题（重复题号定位答案区 9．D）不得误报找不到")
    void noDivider2024Physics() {
        List<Content> contents = retrieve("2024 北京物理第9题答案");
        assertEquals(List.of("2024_北京_物理.md"), sources(contents));
        String text = contents.get(0).textSegment().text();
        assertFalse(text.contains("未能定位") || text.contains("题库中未标注"));
        assertTrue(text.contains("【题干】") && (text.contains("9．D") || text.contains("9. D")));
    }

    @Test
    @DisplayName("纯字母答案表兜底：2020 生物第9题（BCDBD/DCBAC/ABACB）不得误报找不到")
    void letterAnswerTable2020Biology() {
        List<Content> contents = retrieve("2020 北京生物第9题答案");
        assertEquals(List.of("2020_北京_生物.md"), sources(contents));
        String text = contents.get(0).textSegment().text();
        assertFalse(text.contains("未能定位") || text.contains("题库中未标注"));
        assertTrue(text.contains("GLUT4"));
        assertTrue(text.contains("答案表") || text.contains("【参考答案与解析】"));
    }

    @Test
    @DisplayName("无答案分隔行：2024 数学第9题（重复题号定位答案区）不得误报找不到")
    void noDivider2024Math() {
        List<Content> contents = retrieve("2024 北京数学第9题答案");
        assertEquals(List.of("2024_北京_数学.md"), sources(contents));
        String text = contents.get(0).textSegment().text();
        assertFalse(text.contains("未能定位") || text.contains("题库中未标注"));
        assertTrue(text.contains("【题干】"));
        assertTrue(text.contains("【参考答案与解析】") || text.contains("【答案区上下文"));
    }

    @Test
    @DisplayName("OCR 卷括号题号：2019 数学文第1题（（1）题干 + （1）C 答案表）不得误报找不到")
    void bracketQuestionNo2019() {
        List<Content> contents = retrieve("2019 北京数学文第1题答案");
        assertEquals(List.of("2019_北京_数学文.md"), sources(contents));
        String text = contents.get(0).textSegment().text();
        assertFalse(text.contains("未能定位") || text.contains("题库中未标注"));
        assertTrue(text.contains("【题干】") && text.contains("集合"));
        assertTrue(text.contains("1. C") || text.contains("（1）C"));
    }

    @Test
    @DisplayName("中文数字题号：给我看下今年高考历史第一题 → 识别题号 1 并命中 2026_北京_历史.md")
    void chineseNumberQuestionNo() {
        List<Content> contents = retrieve("给我看下今年高考历史第一题");
        assertEquals(List.of("2026_北京_历史.md"), sources(contents));
        String text = contents.get(0).textSegment().text();
        assertTrue(text.contains("第 1 题"), "应走单题定位而不是语义召回");
        assertTrue(text.contains("【参考答案与解析】"));
    }

    @Test
    @DisplayName("中文数字题号解析：第一题/第十题/第十二题/第二十三题")
    void chineseQuestionNoParsing() {
        assertEquals(Integer.valueOf(1), BeijingExamKeywordContentRetriever.extractQuestionNo("今年历史第一题"));
        assertEquals(Integer.valueOf(10), BeijingExamKeywordContentRetriever.extractQuestionNo("数学第十题答案"));
        assertEquals(Integer.valueOf(12), BeijingExamKeywordContentRetriever.extractQuestionNo("看下第十二题"));
        assertEquals(Integer.valueOf(23), BeijingExamKeywordContentRetriever.extractQuestionNo("第二十三题"));
    }

    @Test
    @DisplayName("2026 历史第3题：紧凑连写答案表 1.C2.B3.A4.D → 精确题号定位，答案 3. A")
    void compactAnswerTable2026History() {
        String text = retrieve("今年历史第3题").get(0).textSegment().text();
        assertTrue(text.startsWith("【单题定位｜"), "应走精确单题定位，而不是兜底上下文");
        assertTrue(text.contains("3. A"));
        assertFalse(text.contains("请按题号核对"));
    }

    @Test
    @DisplayName("2026 物理第3题：标题行「试题及参考答案」不得被当成答案区分隔行")
    void titleNotTreatedAsAnswerDivider2026Physics() {
        String text = retrieve("今年物理第3题").get(0).textSegment().text();
        assertTrue(text.startsWith("【单题定位｜"), "应走精确单题定位，而不是兜底上下文");
        assertTrue(text.contains("3. 一定质量的理想气体"));
        assertFalse(text.contains("请按题号核对"));
    }

    @Test
    @DisplayName("全库回归：81 份卷每份抽样首/中/末题，库里有题就绝不能报「未能定位」")
    void everyPaperSampleQuestionsNeverReportNotFound() throws Exception {
        Path docsDir = Path.of("src/main/resources/docs");
        java.util.List<Path> files;
        try (var stream = java.nio.file.Files.walk(docsDir)) {
            files = stream.filter(java.nio.file.Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().matches("20\\d{2}_北京_.+\\.md"))
                    .sorted().toList();
        }
        assertEquals(81, files.size(), "知识库应为 81 份真实试卷");
        java.util.regex.Pattern lineNo = java.util.regex.Pattern.compile(
                "^\\s*(?:[（(]\\s*(\\d{1,2})\\s*[)）]|(\\d{1,2})\\s*[.、．](?!\\d))");
        int checked = 0;
        for (Path file : files) {
            String fileName = file.getFileName().toString();
            String[] parts = fileName.replaceFirst("\\.md$", "").split("_");
            String year = parts[0];
            String subject = parts[2];
            List<String> lines = java.nio.file.Files.readAllLines(file, java.nio.charset.StandardCharsets.UTF_8);
            // 取前半段作为题干区，收集该卷实际出现过的题号
            java.util.List<Integer> nos = new java.util.ArrayList<>();
            for (int i = 0; i < lines.size() * 0.5; i++) {
                java.util.regex.Matcher m = lineNo.matcher(lines.get(i));
                if (m.find()) {
                    int no = Integer.parseInt(m.group(1) != null ? m.group(1) : m.group(2));
                    if (!nos.contains(no)) {
                        nos.add(no);
                    }
                }
            }
            assertFalse(nos.isEmpty(), fileName + " 未解析到任何题干题号");
            java.util.Set<Integer> sample = new java.util.LinkedHashSet<>();
            sample.add(nos.get(0));
            sample.add(nos.get(nos.size() / 2));
            sample.add(nos.get(nos.size() - 1));
            for (int no : sample) {
                List<Content> contents = retrieve(year + " 北京" + subject + "第" + no + "题答案");
                assertFalse(contents.isEmpty(), fileName + " 第" + no + "题检索为空");
                assertEquals(List.of(fileName), sources(contents), fileName + " 第" + no + "题命中来源错误");
                String text = String.join("\n", contents.stream().map(c -> c.textSegment().text()).toList());
                assertFalse(text.contains("未能定位到第") || text.contains("题库中未标注第"),
                        fileName + " 第" + no + "题在题库中存在却报找不到: " + text.substring(0, Math.min(120, text.length())));
                checked++;
            }
        }
        System.out.println("[全库回归] 已核验 " + files.size() + " 份试卷 / " + checked + " 道题，零误报找不到");
    }

    @Test
    @DisplayName("答案准确性：2020 数学第1题不得把解析正文里的句子当答案（应为 1. D）")
    void math2020Q1AnswerIsLetter() {
        String text = retrieve("2020 北京数学第1题答案").get(0).textSegment().text();
        assertTrue(text.contains("1. D"), "应抽取到答案 D");
        assertFalse(text.contains("由于函数y"), "不应把第6题解析正文当成第1题答案");
    }

    @Test
    @DisplayName("英语空号题号（行内/行尾/括号）：2019 第9题、2024 第17题、2025 第13题、2018 第51题")
    void englishInlineBlanks() {
        String t1 = retrieve("2019 北京英语第9题答案").get(0).textSegment().text();
        assertTrue(t1.contains("9. who/that") && !t1.contains("meaningful"), "第9题答案不应带上第10题: " + t1);
        String t2 = retrieve("2024 北京英语第17题答案").get(0).textSegment().text();
        assertTrue(t2.contains("17. who") && t2.contains("Tinniswood"));
        String t3 = retrieve("2025 北京英语第13题答案").get(0).textSegment().text();
        assertTrue(t3.contains("13. what"));
        String t4 = retrieve("2018 北京英语第51题答案").get(0).textSegment().text();
        assertTrue(t4.contains("51. F"));
    }

    @Test
    @DisplayName("混用题号与详解答案：2017 英语第59题（（59）题干 + 59．D 详解）与第16题（听力填空）")
    void mixedNumbering2017English() {
        String t59 = retrieve("2017 北京英语第59题答案").get(0).textSegment().text();
        assertTrue(t59.contains("【题干】") && t59.contains("TOKNOW") && t59.contains("59. D"));
        String t16 = retrieve("2017 北京英语第16题答案").get(0).textSegment().text();
        assertTrue(t16.contains("16. dictionary"));
    }

    @Test
    @DisplayName("补齐后的 2026 数学第2题与 2026 语文第11题应能定位到完整题干")
    void repairedData2026() {
        String t2 = retrieve("2026 北京数学第2题答案").get(0).textSegment().text();
        assertTrue(t2.contains("z_1=3-2i") && t2.contains("2. A"));
        String t11 = retrieve("2026 北京语文第11题答案").get(0).textSegment().text();
        assertTrue(t11.contains("下列对这首词中语句的解读") && t11.contains("11. C"));
    }

    @Test
    @DisplayName("全库题号连续性：81 份卷按 ExamPaperParser 切分后，题号 1..max 不得断号（不漏题）")
    void everyPaperQuestionNumbersContiguous() {
        List<ExamQuestionSplitter.ExamQuestion> all = new ExamQuestionSplitter().split(Path.of("src/main/resources/docs"));
        java.util.Map<String, java.util.TreeSet<Integer>> byFile = new java.util.TreeMap<>();
        for (ExamQuestionSplitter.ExamQuestion q : all) {
            byFile.computeIfAbsent(q.fileName(), k -> new java.util.TreeSet<>()).add(q.questionNo());
        }
        assertEquals(81, byFile.size(), "81 份试卷都应切出题目");
        java.util.List<String> gaps = new java.util.ArrayList<>();
        for (var e : byFile.entrySet()) {
            int max = e.getValue().last();
            for (int no = 1; no <= max; no++) {
                if (!e.getValue().contains(no)) {
                    gaps.add(e.getKey() + "#" + no);
                }
            }
        }
        assertTrue(gaps.isEmpty(), "以下题号缺失: " + gaps);
    }
}

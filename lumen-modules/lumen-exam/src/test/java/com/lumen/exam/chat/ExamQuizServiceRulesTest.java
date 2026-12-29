package com.lumen.exam.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * 组卷题源规则的单测：不打库、不起 Spring，只验「哪门课从哪张卷的哪些题号段取题」这套判定。
 *
 * <p>这套规则决定了「选化学会不会出到物理题」，一旦题号段写错，错误是静默的（题目照样出，科目却是错的），
 * 所以用参数化用例把每个边界题号都钉死。</p>
 */
class ExamQuizServiceRulesTest {

    @Test
    @DisplayName("现行单科只取自己的卷子")
    void currentSubjectUsesOwnPaper() {
        List<ExamQuizService.QuestionSlice> plan = ExamQuizService.sourcePlan("化学", 2023);
        assertEquals(1, plan.size());
        assertEquals("化学", plan.get(0).subject());
        assertTrue(plan.get(0).ranges() == null, "整卷取题时 ranges 必须为 null");
    }

    @Test
    @DisplayName("2017—2019 的化学/物理/生物连带取理综卷的对应题号段")
    void compositeSubjectsJoinLiZong() {
        Map<String, int[][]> expected = Map.of(
                "化学", new int[][] {{6, 12}, {25, 28}},
                "物理", new int[][] {{13, 24}},
                "生物", new int[][] {{1, 5}, {29, 31}});
        for (int year = 2017; year <= 2019; year++) {
            for (Map.Entry<String, int[][]> entry : expected.entrySet()) {
                List<ExamQuizService.QuestionSlice> plan = ExamQuizService.sourcePlan(entry.getKey(), year);
                assertEquals(2, plan.size(), entry.getKey() + "|" + year + " 应该同时取本科和理综");
                ExamQuizService.QuestionSlice composite = plan.get(1);
                assertEquals("理综", composite.subject());
                assertArrayEqualsIgnoreOrder(entry.getValue(), composite.ranges());
            }
        }
    }

    @Test
    @DisplayName("2017—2019 的历史/地理/政治连带取文综卷的对应题号段")
    void compositeSubjectsJoinWenZong() {
        Map<String, int[][]> expected = Map.of(
                "地理", new int[][] {{1, 11}, {36, 36}},
                "历史", new int[][] {{12, 23}, {37, 37}},
                "政治", new int[][] {{24, 35}, {38, 38}});
        for (int year = 2017; year <= 2019; year++) {
            for (Map.Entry<String, int[][]> entry : expected.entrySet()) {
                List<ExamQuizService.QuestionSlice> plan = ExamQuizService.sourcePlan(entry.getKey(), year);
                assertEquals(2, plan.size());
                assertEquals("文综", plan.get(1).subject());
                assertArrayEqualsIgnoreOrder(entry.getValue(), plan.get(1).ranges());
            }
        }
    }

    @Test
    @DisplayName("2017—2019 的数学合并文科数学与理科数学两卷")
    void mathMergesWenAndLi() {
        List<ExamQuizService.QuestionSlice> plan = ExamQuizService.sourcePlan("数学", 2018);
        Set<String> papers = new HashSet<>();
        plan.forEach(slice -> papers.add(slice.subject()));
        assertEquals(Set.of("数学", "数学文", "数学理"), papers);
        plan.forEach(slice -> assertTrue(slice.ranges() == null, "数学按整卷取，不切题号段"));
    }

    @Test
    @DisplayName("语文、英语、文综本身在旧年份不额外挂别的卷")
    void plainSubjectsStay() {
        for (String subject : List.of("语文", "英语", "文综", "理综", "数学文", "数学理")) {
            List<ExamQuizService.QuestionSlice> plan = ExamQuizService.sourcePlan(subject, 2018);
            assertEquals(1, plan.size(), subject + " 不应挂别的卷");
            assertEquals(subject, plan.get(0).subject());
        }
    }

    @ParameterizedTest(name = "理综第 {0} 题属于 {1}")
    @DisplayName("理综题号段逐题归属：一道题只能落到唯一一科")
    @CsvSource({
            "1,生物", "5,生物", "6,化学", "12,化学", "13,物理", "20,物理", "21,物理", "24,物理",
            "25,化学", "28,化学", "29,生物", "31,生物"})
    void liZongSegments(int no, String expected) {
        assertEquals(expected, singleSubjectOf("理综", no));
    }

    @ParameterizedTest(name = "文综第 {0} 题属于 {1}")
    @DisplayName("文综题号段逐题归属：39—41 三科交叉题不拆给任何单科")
    @CsvSource({
            "1,地理", "11,地理", "12,历史", "23,历史", "24,政治", "35,政治",
            "36,地理", "37,历史", "38,政治"})
    void wenZongSegments(int no, String expected) {
        assertEquals(expected, singleSubjectOf("文综", no));
    }

    @Test
    @DisplayName("文综 39—41 综合题与理综范围外题号不归属任何单科")
    void crossSubjectQuestionsHaveNoOwner() {
        for (int no : new int[] {39, 40, 41}) {
            assertTrue(ExamQuizService.aliasSubjectsOf("文综", 2018, no).isEmpty(),
                    "文综 " + no + " 是三科交叉综合题，不能算到某一科");
        }
        assertTrue(ExamQuizService.aliasSubjectsOf("理综", 2018, 32).isEmpty(), "理综 32 题超出所有题号段");
        assertTrue(ExamQuizService.aliasSubjectsOf("理综", 2018, 0).isEmpty());
    }

    @Test
    @DisplayName("2020 年起综合卷不再参与映射")
    void compositeMappingStopsAt2020() {
        assertTrue(ExamQuizService.aliasSubjectsOf("理综", 2020, 8).isEmpty());
        assertTrue(ExamQuizService.aliasSubjectsOf("文综", 2020, 40).isEmpty());
    }

    @Test
    @DisplayName("数学文/数学理在旧年份同时算作数学的题源")
    void mathPapersAliasToMath() {
        assertEquals(List.of("数学"), ExamQuizService.aliasSubjectsOf("数学文", 2019, 3));
        assertEquals(List.of("数学"), ExamQuizService.aliasSubjectsOf("数学理", 2019, 3));
        assertTrue(ExamQuizService.aliasSubjectsOf("数学", 2020, 3).isEmpty());
    }

    @Test
    @DisplayName("同一张综合卷的同一个题号不会被两门课同时认领")
    void noDoubleClaim() {
        for (Map.Entry<String, Map<String, int[][]>> paper : ExamQuizService.COMPOSITE_SPLIT.entrySet()) {
            for (int no = 1; no <= 45; no++) {
                List<String> owners = ExamQuizService.aliasSubjectsOf(paper.getKey(), 2018, no);
                assertTrue(owners.size() <= 1,
                        paper.getKey() + " 第 " + no + " 题被多门课同时认领：" + owners);
            }
        }
    }

    @Test
    @DisplayName("题号段覆盖整卷且每科都有可出的题")
    void everySegmentIsUsable() {
        for (Map.Entry<String, Map<String, int[][]>> paper : ExamQuizService.COMPOSITE_SPLIT.entrySet()) {
            for (Map.Entry<String, int[][]> subject : paper.getValue().entrySet()) {
                int total = 0;
                for (int[] range : subject.getValue()) {
                    assertTrue(range[0] <= range[1], "题号段上下界写反：" + subject.getKey());
                    total += range[1] - range[0] + 1;
                }
                assertTrue(total > 0, paper.getKey() + " 的 " + subject.getKey() + " 没有题号段");
            }
        }
    }

    @Test
    @DisplayName("切片命中判定对越界与错卷都返回 false")
    void sliceHitGuards() {
        ExamQuizService.QuestionSlice slice = new ExamQuizService.QuestionSlice("理综", new int[][] {{6, 12}});
        assertTrue(ExamQuizService.sliceHit(slice, "理综", 6));
        assertTrue(ExamQuizService.sliceHit(slice, "理综", 12));
        assertFalse(ExamQuizService.sliceHit(slice, "理综", 5));
        assertFalse(ExamQuizService.sliceHit(slice, "理综", 13));
        assertFalse(ExamQuizService.sliceHit(slice, "文综", 6), "卷名不符必须不命中");
        ExamQuizService.QuestionSlice whole = new ExamQuizService.QuestionSlice("化学", null);
        assertTrue(ExamQuizService.sliceHit(whole, "化学", 1));
        assertFalse(ExamQuizService.sliceHit(whole, "物理", 1));
    }

    private static String singleSubjectOf(String paper, int no) {
        List<String> owners = ExamQuizService.aliasSubjectsOf(paper, 2018, no);
        assertEquals(1, owners.size(), paper + " 第 " + no + " 题应当且只应当属于一门单科，实际：" + owners);
        return owners.get(0);
    }

    private static void assertArrayEqualsIgnoreOrder(int[][] expected, int[][] actual) {
        assertEquals(expected.length, actual.length, "题号段数量不一致");
        List<String> left = new ArrayList<>();
        for (int[] r : expected) {
            left.add(r[0] + "-" + r[1]);
        }
        List<String> right = new ArrayList<>();
        for (int[] r : actual) {
            right.add(r[0] + "-" + r[1]);
        }
        left.sort(null);
        right.sort(null);
        assertEquals(left, right);
    }
}

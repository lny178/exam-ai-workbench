package com.lumen.exam.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class PaperFileServiceTest {

    /** 与 PaperStorage 默认值保持一致：用例要真的找到 PDF 才能断言链接结构 */
    private static final Path PAPER_ROOT = Path.of(System.getProperty("exam.paper-root", "doc/北京高考真题PDF"));

    private final PaperFileService paperFileService = new PaperFileService();

    @BeforeEach
    void requirePaperArchive() {
        assumeTrue(Files.isDirectory(PAPER_ROOT),
                "缺少试卷库目录 " + PAPER_ROOT.toAbsolutePath()
                        + "，跳过依赖真实 PDF 的用例（可用 -Dexam.paper-root=... 指定）");
    }

    @Test
    @DisplayName("同时要多个年份：2019 和 2026 语文试卷 → 返回两份")
    void resolvesMultipleYears() {
        List<PaperFileService.PaperLink> links = paperFileService.resolve("2019 和 2026 语文试卷都给我");
        assertEquals(2, links.size());
        assertEquals(2019, links.get(0).year());
        assertEquals("语文", links.get(0).subject());
        assertEquals(2026, links.get(1).year());
        assertEquals("语文", links.get(1).subject());
    }

    @Test
    @DisplayName("年份区间展开：2020 到 2024 数学真题 → 5 份，达到单次展示上限但不超过")
    void expandsYearRange() {
        List<PaperFileService.PaperLink> links = paperFileService.resolve("2020 到 2024 数学真题");
        assertEquals(5, links.size());
        assertEquals(List.of(2020, 2021, 2022, 2023, 2024),
                links.stream().map(PaperFileService.PaperLink::year).toList());
        assertTrue(links.stream().allMatch(link -> "数学".equals(link.subject())));
    }

    @Test
    @DisplayName("超过 5 套：2020 到 2026 地理真题 → 解析出 7 份，由调用方给出友好提示")
    void rangeExceedsLimit() {
        List<PaperFileService.PaperLink> links = paperFileService.resolve("2020 到 2026 地理真题");
        assertEquals(7, links.size());
        assertTrue(links.size() > PaperFileService.MAX_CARDS_PER_ASK);
    }

    @Test
    @DisplayName("问法不明确：没写年份 → 不返回卡片，但识别为要试卷（交给大模型反问）")
    void unclearPaperAskReturnsEmptyButDetected() {
        String message = "给我来几套真题吧";
        assertTrue(paperFileService.resolve(message).isEmpty());
        assertTrue(paperFileService.isPaperAsk(message));
    }

    @Test
    @DisplayName("相对年份：给我近五年历史试卷 → 展开为最近 5 年的 5 套，正好不超上限")
    void resolvesRecentYears() {
        int now = Math.min(Math.max(LocalDate.now().getYear(), 2017), 2026);
        List<PaperFileService.PaperLink> links = paperFileService.resolve("给我近五年历史试卷");
        assertEquals(5, links.size());
        for (int i = 0; i < 5; i++) {
            assertEquals(now - 4 + i, links.get(i).year());
            assertEquals("历史", links.get(i).subject());
        }
        assertTrue(links.size() <= PaperFileService.MAX_CARDS_PER_ASK);
    }

    @Test
    @DisplayName("相对年份：阿拉伯数字与空格——最近 3 年数学真题 → 3 套")
    void resolvesRecentYearsWithArabicNumber() {
        int now = Math.min(Math.max(LocalDate.now().getYear(), 2017), 2026);
        List<PaperFileService.PaperLink> links = paperFileService.resolve("最近 3 年数学真题");
        assertEquals(3, links.size());
        assertEquals(now - 2, links.get(0).year());
        assertEquals("数学", links.get(0).subject());
        assertEquals(now, links.get(2).year());
    }

    @Test
    @DisplayName("相对年份：近十年历史试卷 → 库内实际收录 2020 年起各年（2026 年时为 7 套，走友好提示）")
    void recentTenYearsHistoryExceedsLimit() {
        int now = Math.min(Math.max(LocalDate.now().getYear(), 2017), 2026);
        List<PaperFileService.PaperLink> links = paperFileService.resolve("近十年历史试卷");
        assertEquals(now - 2020 + 1, links.size());
        assertEquals(2020, links.get(0).year());
        if (now >= 2025) {
            assertTrue(links.size() > PaperFileService.MAX_CARDS_PER_ASK);
        }
    }

    @Test
    @DisplayName("历年：历年语文试卷 → 2017 至当年每一年的语文卷，超过 5 套")
    void wholeLibraryExpandsAllYears() {
        int now = Math.min(Math.max(LocalDate.now().getYear(), 2017), 2026);
        List<PaperFileService.PaperLink> links = paperFileService.resolve("历年语文试卷");
        assertEquals(now - 2017 + 1, links.size());
        assertEquals(2017, links.get(0).year());
        assertEquals(now, links.get(links.size() - 1).year());
        assertTrue(links.size() > PaperFileService.MAX_CARDS_PER_ASK);
    }

    @Test
    @DisplayName("年份科目组合未收录：2024 文综 → 不返回卡片，但识别为要试卷")
    void missingCombinationReturnsEmptyButDetected() {
        String message = "2024 文综真题";
        assertTrue(paperFileService.resolve(message).isEmpty());
        assertTrue(paperFileService.isPaperAsk(message));
    }

    @Test
    @DisplayName("普通问题不会被误判为要试卷")
    void normalQuestionIsNotPaperAsk() {
        assertFalse(paperFileService.isPaperAsk("这道题为什么选 C？"));
    }
}

package com.lumen.exam.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class PaperPageServiceTest {

    /** 与 PaperStorage 默认值保持一致：用例要真的能打开原卷 PDF 才能断言渲染结果 */
    private static final Path PAPER_ROOT = Path.of(System.getProperty("exam.paper-root", "doc/北京高考真题PDF"));

    private final PaperPageService paperPageService = new PaperPageService(new PaperFileService());

    @BeforeEach
    void requirePaperArchive() {
        assumeTrue(Files.isDirectory(PAPER_ROOT),
                "缺少试卷库目录 " + PAPER_ROOT.toAbsolutePath()
                        + "，跳过依赖真实 PDF 的用例（可用 -Dexam.paper-root=... 指定）");
    }

    /** 题页索引是人工逐卷核对出来的外部数据，缺某卷索引时相关用例只能跳过，不能算代码失败 */
    private static void requirePageIndex(int year, String subject) {
        Path index = new PaperStorage().indexDir().resolve(year + "_北京_" + subject + ".json");
        assumeTrue(Files.exists(index), "缺少题页索引 " + index.getFileName() + "，跳过该用例");
    }

    private static QuestionCard card(int year, String subject, int no, String stem) {
        String content = "【单题定位｜出处：" + year + "_北京_" + subject + ".md｜" + year + " 北京 " + subject + "｜第 " + no + " 题】\n"
                + "【题干】\n" + no + ". " + stem + "\n"
                + "A. 甲 B. 乙\nC. 丙 D. 丁\n"
                + "【参考答案与解析】\n" + no + ". C\n";
        QuestionCard c = QuestionCard.parse(content);
        assertNotNull(c);
        return c;
    }

    private static void assertPng(Optional<byte[]> png) {
        assertTrue(png.isPresent());
        byte[] bytes = png.get();
        assertTrue(bytes.length > 1024);
        // PNG 文件头 89 50 4E 47
        assertEquals((byte) 0x89, bytes[0]);
        assertEquals('P', bytes[1]);
        assertEquals('N', bytes[2]);
        assertEquals('G', bytes[3]);
    }

    @Test
    @DisplayName("含图原卷（2025 地理）：题卡标记 PAGE，并能渲染出题图页 PNG")
    void embeddedPdfRendersQuestionPage() {
        QuestionCard card = card(2025, "地理", 10, "图（b）中，功能区Ⅰ、功能区Ⅱ分别为（ ）");
        paperPageService.enrich(card);
        assertEquals("PAGE", card.getFigureStatus());
        assertTrue(card.getImagePageUrl().contains("/question/10/page"));
        assertTrue(card.getPdfUrl().startsWith("/exam/papers/2025/"));
        assertPng(paperPageService.renderQuestionPage(2025, "地理", 10));
    }

    @Test
    @DisplayName("含图原卷（2026 政治）：Word 转出的原卷含图表，按文字层定位并渲染第 13 题所在页")
    void politicsPdfPageLocatedByTextLayer() {
        QuestionCard card = card(2026, "政治", 13, "下图展示了 AI 产业链的主要构成");
        paperPageService.enrich(card);
        assertEquals("PAGE", card.getFigureStatus());
        assertTrue(card.getImagePageUrl().contains("/question/13/page"));
        assertPng(paperPageService.renderQuestionPage(2026, "政治", 13));
    }

    @Test
    @DisplayName("扫描原卷（2026 地理）：无文字层，靠题页索引定位第 10 题所在页并渲染 PNG")
    void scannedPdfPageLocatedByIndex() {
        requirePageIndex(2026, "地理");
        QuestionCard card = card(2026, "地理", 10, "图（b）中，功能区Ⅰ、功能区Ⅱ分别为（ ）");
        paperPageService.enrich(card);
        assertEquals("PAGE", card.getFigureStatus());
        assertTrue(card.getImagePageUrl().contains("/question/10/page"));
        assertPng(paperPageService.renderQuestionPage(2026, "地理", 10));
    }

    @Test
    @DisplayName("含图原卷（2025 英语）：完形填空空号 ____11____ 也可定位到所在页")
    void englishBlankQuestionPageLocated() {
        requirePageIndex(2025, "英语");
        QuestionCard card = card(2025, "英语", 11, "It's ____11____ (peace), especially around sunset.");
        paperPageService.enrich(card);
        assertEquals("PAGE", card.getFigureStatus());
        assertTrue(card.getImagePageUrl().contains("/question/11/page"));
        assertPng(paperPageService.renderQuestionPage(2025, "英语", 11));
    }

    @Test
    @DisplayName("扫描原卷（2026 语文）：靠题页索引定位第 11 题所在页并渲染 PNG")
    void chineseScannedPdfPageLocatedByIndex() {
        requirePageIndex(2026, "语文");
        QuestionCard card = card(2026, "语文", 11, "下列对这首词中语句的解读，不正确的一项是（ ）");
        paperPageService.enrich(card);
        assertEquals("PAGE", card.getFigureStatus());
        assertTrue(card.getImagePageUrl().contains("/question/11/page"));
        assertPng(paperPageService.renderQuestionPage(2026, "语文", 11));
    }

    @Test
    @DisplayName("题页索引完整性：所有索引页码不越界，且能渲染出对应 PNG")
    void allPageIndexesResolve() throws Exception {
        Path dir = new PaperStorage().indexDir();
        assertTrue(Files.isDirectory(dir));
        ObjectMapper json = new ObjectMapper();
        int checked = 0;
        try (Stream<Path> files = Files.list(dir)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".json")).toList()) {
                String base = file.getFileName().toString().replace(".json", "");
                String[] parts = base.split("_北京_");
                int year = Integer.parseInt(parts[0]);
                String subject = parts[1];
                JsonNode questions = json.readTree(file.toFile()).path("questions");
                assertTrue(questions.size() > 0, base + " 索引不能为空");
                var pdf = new PaperFileService().findPdf(year, subject);
                assertTrue(pdf.isPresent(), base + " 未找到对应 PDF");
                int pages;
                try (PDDocument doc = Loader.loadPDF(pdf.get().toFile())) {
                    pages = doc.getNumberOfPages();
                }
                var fields = questions.fields();
                while (fields.hasNext()) {
                    var entry = fields.next();
                    int page = entry.getValue().asInt();
                    assertTrue(page >= 1 && page <= pages,
                            base + " 第 " + entry.getKey() + " 题页码越界: " + page + "/" + pages);
                    checked++;
                }
                // 每份索引抽样渲染首题，确认索引与 PDF 文件匹配
                int firstNo = Integer.parseInt(questions.fieldNames().next());
                assertPng(paperPageService.renderQuestionPage(year, subject, firstNo));
            }
        }
        assertTrue(checked >= 100, "题页索引覆盖题数应不少于 100，实际 " + checked);
    }
}

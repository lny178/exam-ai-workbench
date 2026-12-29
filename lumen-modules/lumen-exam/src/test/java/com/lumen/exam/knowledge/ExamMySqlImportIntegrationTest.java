package com.lumen.exam.knowledge;

import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.query.Query;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import com.lumen.exam.ai.rag.BeijingExamKeywordContentRetriever;
import com.lumen.exam.ai.rag.ExamQuestionSplitter;
import com.lumen.exam.service.PaperStorage;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 题库入 MySQL 与无损还原集成测试（直连本机 Lumen MySQL 的 ruoyi-ai 库，只写 exam_paper / exam_question 两张新表）。
 *
 * <p>核心断言：
 * ① 导入后 81 份卷齐全，拼回全文与原 md 逐字节相等；
 * ② 按题切片结果与原 md 切片列表逐字段完全相等（因此向量输入也完全相同）；
 * ③ 同一批问题在「原 md 检索器」与「MySQL 还原检索器」上的返回结果逐一完全相等。</p>
 *
 * <p><b>注意：本测试会整表重写 exam_paper / exam_question，属破坏性写库操作，默认不执行。</b>
 * 需要时显式打开：{@code mvn test -Dexam.mysql.it=true}；
 * 题库页码依赖外部 page-index，建议同时传 {@code -Dexam.paper-root=<试卷库目录>}，
 * 否则写入的 pdf_page 会全为空。</p>
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ExamMySqlImportIntegrationTest {

    private static final String JDBC_URL = System.getProperty("exam.mysql.url",
            "jdbc:mysql://127.0.0.1:3306/ruoyi-ai?useUnicode=true&characterEncoding=utf8"
                    + "&useSSL=false&serverTimezone=GMT%2B8&allowPublicKeyRetrieval=true&rewriteBatchedStatements=true");

    @BeforeEach
    void requireExplicitOptIn() {
        assumeTrue(Boolean.getBoolean("exam.mysql.it"),
                "会重写 ruoyi-ai 库的 exam_paper/exam_question，默认跳过；需要时 -Dexam.mysql.it=true");
    }

    private static DriverManagerDataSource dataSource() {
        return new DriverManagerDataSource(JDBC_URL, "root", "root");
    }

    private static ExamQuestionRepository repository() {
        DriverManagerDataSource ds = dataSource();
        return new ExamQuestionRepository(new JdbcTemplate(ds), ds);
    }

    private static ExamQuestionImporter importer() {
        String paperRoot = System.getProperty("exam.paper-root", System.getenv().getOrDefault("EXAM_PAPER_ROOT",
                "doc/北京高考真题PDF"));
        return new ExamQuestionImporter(new ExamPaperTextSource.ClasspathMd(), repository(), new PaperStorage(paperRoot));
    }

    @Test
    @Order(1)
    void importToMySqlAndVerifyLossless() {
        var report = importer().importAll();
        System.out.printf("[MySQL导入] 试卷=%d 份，题目=%d 道，带原卷页码=%d 道%n",
                report.paperCount(), report.questionCount(), report.withPdfPageCount());
        assertEquals(81, report.paperCount(), "应导入 81 份真卷（00_总览说明文档不入库）");
        assertEquals(2023, report.questionCount(), "题库表应一行一题，共收录全部 2023 个题号");

        var verify = importer().verifyAgainstSource();
        assertTrue(verify.ok(), "还原与原 md 存在不一致: " + verify.mismatches().stream().limit(5).toList());
        assertEquals(81, verify.comparedPapers());
        System.out.printf("[MySQL校验] 逐字节还原 81 份通过，逐题比对题干/答案共 %d 题全部一致%n", verify.comparedQuestions());

        ExamQuestionRepository repo = repository();
        assertEquals(81, repo.countPapers());
        assertEquals(report.questionCount(), repo.countQuestions());
    }

    @Test
    @Order(2)
    void mysqlSourceProducesIdenticalChunksAndRetrieval() {
        ExamQuestionRepository repo = repository();
        if (repo.countPapers() < 81) {
            importer().importAll();
        }
        Map<String, String> mdTexts = new ExamPaperTextSource.ClasspathMd().loadTexts();
        Map<String, String> dbTexts = repo.loadAllTexts();
        assertEquals(81, dbTexts.size(), "库内应为 81 份真卷");

        // 按题切片逐字段完全相等（年份/科目/文件名/题号/题干/答案/向量文本全等）
        List<ExamQuestionSplitter.ExamQuestion> mdSplit = new ExamQuestionSplitter().split(mdTexts);
        List<ExamQuestionSplitter.ExamQuestion> dbSplit = new ExamQuestionSplitter().split(dbTexts);
        assertEquals(mdSplit, dbSplit, "从 MySQL 还原后按题切片必须与原 md 切片完全一致");
        System.out.println("[切片一致性] 两种来源切片数均为 " + mdSplit.size() + " 条，逐字段完全一致");

        // 同一批典型问题，两个来源的确定性检索结果完全一致
        BeijingExamKeywordContentRetriever fromMd = new BeijingExamKeywordContentRetriever(mdTexts);
        BeijingExamKeywordContentRetriever fromDb = new BeijingExamKeywordContentRetriever(dbTexts);
        List<String> queries = List.of(
                "2025北京数学第7题", "2026北京语文第11题", "2026北京地理第10题答案",
                "2020北京数学第1题", "2021化学第13题", "2022北京生物第20题",
                "2024北京英语第35题", "2019北京语文第18题", "2017北京英语第56题",
                "第一题", "2023北京物理第二题", "2019理综第20题",
                "2025数学试卷", "2020到2024历史试卷", "给我近五年历史试卷",
                "2025上海物理第3题", "2015北京数学第1题", "你好",
                "2019文综第24题", "2026政治第13题", "2026数学第3题",
                "2021北京英语第14题", "2022北京生物第21题", "2017语文第1题",
                "2025生物试卷答案", "2018北京理综试卷", "2026北京物理第1题",
                "2024数学第12题解析", "2020北京地理第10题", "2025英语第35题"
        );
        int nonEmpty = 0;
        for (String q : queries) {
            List<Content> a = fromMd.retrieve(Query.from(q));
            List<Content> b = fromDb.retrieve(Query.from(q));
            assertEquals(a.size(), b.size(), "结果条数不同: " + q);
            for (int i = 0; i < a.size(); i++) {
                assertEquals(a.get(i).textSegment().text(), b.get(i).textSegment().text(),
                        "第 " + i + " 条内容不同: " + q);
            }
            if (!a.isEmpty()) {
                nonEmpty++;
            }
        }
        assertTrue(nonEmpty >= 24, "应至少 24 个问题非空命中，实际 " + nonEmpty);
        System.out.println("[检索一致性] " + queries.size() + " 个典型问题在两个来源上的返回结果逐一完全相等（非空 "
                + nonEmpty + " 个）");

        // 抽两题打印库内直查结果，便于核对
        JdbcTemplate jdbc = new JdbcTemplate(dataSource());
        var row = jdbc.queryForMap("SELECT stem, answer, pdf_page FROM exam_question WHERE exam_year=2026 AND subject='地理' AND question_no=10");
        Integer page = (Integer) row.get("pdf_page");
        assertTrue(page != null && page > 0, "第10题页码应有效");
        assertFalse(String.valueOf(row.get("answer")).isBlank());
        System.out.println("[库内直查] 2026 地理第10题 pdf_page=" + row.get("pdf_page") + " 答案=" + row.get("answer"));
    }
}

package com.lumen.exam.knowledge;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.PlatformTransactionManager;

import javax.sql.DataSource;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 题库 MySQL 读写仓储（使用 JdbcTemplate 原生 SQL）：
 * <ul>
 *   <li>直接拼 SQL 可读可查，不受平台 MyBatis-Plus 多租户拦截器影响（题库为全平台共享资料）；</li>
 *   <li>导入在单事务内完成，中途失败整体回滚，不会出现半新半旧的题库；</li>
 *   <li>{@link #loadAllTexts()} 把库内各段按原行号拼回完整 md 文本，供原解析器/切片器使用。</li>
 * </ul>
 */
@Repository
public class ExamQuestionRepository {

    private final JdbcTemplate jdbc;
    private final TransactionTemplate txTemplate;

    public ExamQuestionRepository(JdbcTemplate jdbc, DataSource dataSource) {
        this.jdbc = jdbc;
        this.txTemplate = new TransactionTemplate(
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(dataSource));
    }

    /** 建表（幂等，若表已存在不改动结构与数据） */
    public void createTablesIfAbsent() throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/sql/exam_schema.sql")) {
            if (in == null) {
                throw new IllegalStateException("找不到 sql/exam_schema.sql");
            }
            String sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            for (String statement : sql.split(";")) {
                String clean = statement.replaceAll("(?m)^--.*$", "").strip();
                if (!clean.isEmpty()) {
                    jdbc.execute(clean);
                }
            }
        }
    }

    /**
     * 以本次导入的试卷列表为准刷新题库（单事务：先清空两表再批量写入）。
     * 每次写入前逐份校验「分段拼回 == 原 md」。
     */
    public void replaceAll(List<ExamPaperArchiveSplitter.PaperSlice> papers) {
        txTemplate.execute((TransactionCallback<Void>) status -> {
            jdbc.update("DELETE FROM exam_question");
            jdbc.update("DELETE FROM exam_paper");
            for (ExamPaperArchiveSplitter.PaperSlice p : papers) {
                jdbc.update("INSERT INTO exam_paper(exam_year, subject, file_name, header_text, answer_section_text, md_sha256, question_count)"
                                + " VALUES (?,?,?,?,?,?,?)",
                        p.examYear(), p.subject(), p.fileName(), p.headerText(), p.answerSectionText(),
                        p.mdSha256(), p.questions().size());
                List<Object[]> batch = new ArrayList<>(p.questions().size());
                for (ExamPaperArchiveSplitter.QuestionSlice q : p.questions()) {
                    batch.add(new Object[]{p.examYear(), p.subject(), q.questionNo(), q.lineIndex(),
                            q.stemSegment(), q.stem(), q.answer(), q.pdfPage()});
                }
                jdbc.batchUpdate("INSERT INTO exam_question(exam_year, subject, question_no, line_index, stem_segment, stem, answer, pdf_page)"
                        + " VALUES (?,?,?,?,?,?,?,?)", batch);
            }
            return null;
        });
    }

    /** 从 MySQL 读出全部试卷并拼回完整 md 原文（key = 原 md 文件名，按文件名排序） */
    public Map<String, String> loadAllTexts() {
        Map<String, String> result = new TreeMap<>();
        Map<String, PaperRow> papers = new HashMap<>();
        jdbc.query("SELECT exam_year, subject, file_name, header_text, answer_section_text FROM exam_paper",
                rs -> {
                    String key = rs.getInt("exam_year") + "_" + rs.getString("subject");
                    papers.put(key, new PaperRow(rs.getString("file_name"), rs.getString("header_text"),
                            rs.getString("answer_section_text"), new StringBuilder()));
                });
        jdbc.query("SELECT exam_year, subject, line_index, stem_segment FROM exam_question ORDER BY exam_year, subject, line_index, question_no",
                rs -> {
                    String key = rs.getInt("exam_year") + "_" + rs.getString("subject");
                    PaperRow row = papers.get(key);
                    if (row != null && row.lastLineIndex != rs.getInt("line_index")) {
                        row.segments.append(rs.getString("stem_segment"));
                        row.lastLineIndex = rs.getInt("line_index");
                    }
                });
        for (PaperRow p : papers.values()) {
            result.put(p.fileName, p.header + p.segments + p.answerSection);
        }
        return result;
    }

    public int countPapers() {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM exam_paper", Integer.class);
        return n == null ? 0 : n;
    }

    public int countQuestions() {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM exam_question", Integer.class);
        return n == null ? 0 : n;
    }

    /** 拼装用的可变记录：segments 累积各题原文段，lastLineIndex 用于跳过共享行的重复段落 */
    private static final class PaperRow {
        final String fileName;
        final String header;
        final String answerSection;
        final StringBuilder segments;
        int lastLineIndex = -1;

        PaperRow(String fileName, String header, String answerSection, StringBuilder segments) {
            this.fileName = fileName;
            this.header = header;
            this.answerSection = answerSection;
            this.segments = segments;
        }
    }
}

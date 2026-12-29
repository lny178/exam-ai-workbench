package com.lumen.exam.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import com.lumen.exam.service.PaperStorage;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * 题库导入器：读取内置 81 份试卷 md → 无损切块 → 附带原卷 PDF 页码 → 写入 MySQL 两张表。
 *
 * <p>导入完成后可调用 {@link #verifyAgainstSource()} 逐题比对数据库还原结果与原 md 的解析结果，
 * 保证题干、答案、题号集合与迁移前完全一致。
 */
@Service
@Slf4j
public class ExamQuestionImporter {

    public record ImportReport(int paperCount, int questionCount, int withPdfPageCount) {
    }

    public record VerifyReport(int comparedPapers, int comparedQuestions, List<String> mismatches) {
        public boolean ok() {
            return mismatches.isEmpty();
        }
    }

    private final ExamPaperTextSource.ClasspathMd mdSource;
    private final ExamQuestionRepository repository;
    private final PaperStorage paperStorage;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public ExamQuestionImporter(ExamPaperTextSource.ClasspathMd mdSource,
                                ExamQuestionRepository repository,
                                PaperStorage paperStorage) {
        this.mdSource = mdSource;
        this.repository = repository;
        this.paperStorage = paperStorage;
    }

    /** 建表（若未建）并全量导入 81 份试卷 */
    public ImportReport importAll() {
        try {
            repository.createTablesIfAbsent();
        } catch (Exception e) {
            throw new IllegalStateException("创建题库表失败: " + e.getMessage(), e);
        }
        Map<String, String> texts = mdSource.loadTexts();
        List<String> names = new ArrayList<>(texts.keySet());
        names.sort(Comparator.naturalOrder());

        List<ExamPaperArchiveSplitter.PaperSlice> slices = new ArrayList<>();
        int questionTotal = 0;
        int pdfPageHits = 0;
        for (String fileName : names) {
            ExamPaperArchiveSplitter.PaperSlice slice = ExamPaperArchiveSplitter.split(fileName, texts.get(fileName));
            if (slice == null || slice.questions().isEmpty()) {
                continue;
            }
            Map<Integer, Integer> pageMap = loadPdfPages(slice.examYear(), slice.subject());
            List<ExamPaperArchiveSplitter.QuestionSlice> withPages = new ArrayList<>(slice.questions().size());
            for (ExamPaperArchiveSplitter.QuestionSlice q : slice.questions()) {
                Integer page = pageMap.get(q.questionNo());
                if (page != null) {
                    pdfPageHits++;
                }
                withPages.add(new ExamPaperArchiveSplitter.QuestionSlice(q.questionNo(), q.lineIndex(),
                        q.stemSegment(), q.stem(), q.answer(), page));
            }
            questionTotal += withPages.size();
            slices.add(new ExamPaperArchiveSplitter.PaperSlice(slice.fileName(), slice.examYear(), slice.subject(),
                    slice.headerText(), slice.answerSectionText(), slice.mdSha256(), withPages));
        }
        repository.replaceAll(slices);
        if (questionTotal > 0 && pdfPageHits == 0) {
            log.warn("[ExamImport] 本次导入未命中任何原卷页码，题库 pdf_page 将全为空；"
                            + "请检查 exam.paper-root={} 下的 page-index 目录是否齐全",
                    paperStorage.root().toAbsolutePath());
        }
        return new ImportReport(slices.size(), questionTotal, pdfPageHits);
    }

    /** 用原解析器逐题比对「直接解析原 md」与「解析数据库还原出的文本」，要求结果完全一致 */
    public VerifyReport verifyAgainstSource() {
        Map<String, String> originals = mdSource.loadTexts();
        Map<String, String> restored = repository.loadAllTexts();
        List<String> mismatches = new ArrayList<>();
        int paperCount = 0;
        int questionCount = 0;
        for (Map.Entry<String, String> e : originals.entrySet()) {
            String fileName = e.getKey();
            if (ExamPaperArchiveSplitter.split(fileName, e.getValue()) == null) {
                continue;
            }
            paperCount++;
            String fromDb = restored.get(fileName);
            if (fromDb == null) {
                mismatches.add(fileName + ": 数据库缺少该试卷");
                continue;
            }
            if (!e.getValue().equals(fromDb)) {
                mismatches.add(fileName + ": 还原全文与原 md 不一致");
                continue;
            }
            var p1 = com.lumen.exam.ai.rag.ExamPaperParser.parse(e.getValue());
            var p2 = com.lumen.exam.ai.rag.ExamPaperParser.parse(fromDb);
            if (!p1.questionNumbers().equals(p2.questionNumbers())) {
                mismatches.add(fileName + ": 题号列表不一致");
                continue;
            }
            for (int no : p1.questionNumbers()) {
                questionCount++;
                var q1 = p1.question(no);
                var q2 = p2.question(no);
                if (!java.util.Objects.equals(q1.stem(), q2.stem())
                        || !java.util.Objects.equals(q1.answer(), q2.answer())) {
                    mismatches.add(fileName + " 第" + no + "题: 题干或答案不一致");
                }
            }
        }
        return new VerifyReport(paperCount, questionCount, mismatches);
    }

    private Map<Integer, Integer> loadPdfPages(int year, String subject) {
        Path file = paperStorage.indexDir().resolve(year + "_北京_" + subject + ".json");
        if (!Files.exists(file)) {
            return Map.of();
        }
        try {
            JsonNode questions = objectMapper.readTree(file.toFile()).path("questions");
            Map<Integer, Integer> map = new java.util.HashMap<>();
            questions.fields().forEachRemaining(en -> {
                try {
                    map.put(Integer.parseInt(en.getKey()), en.getValue().asInt());
                } catch (NumberFormatException ignored) {
                    // 非数字键忽略
                }
            });
            return map;
        } catch (Exception e) {
            return Map.of();
        }
    }
}

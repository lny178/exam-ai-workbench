package com.lumen.exam.ai.rag;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * 把 81 份北京高考真题 Markdown 按题号拆成单题，供中文向量模型逐题建索引。
 *
 * <p>题号、题干、答案的抽取全部交给 {@link ExamPaperParser}，与「按题号精确检索」共用同一套解析口径；
 * 本类只负责遍历文件、裁剪长度、拼装向量文本。
 */
public class ExamQuestionSplitter {

    /** 单题送入向量模型的文本上限（BGE-small-zh 最大序列 512 token，中文约 700 字） */
    private static final int STEM_MAX_CHARS = 700;
    private static final int ANSWER_MAX_CHARS = 350;

    public List<ExamQuestion> split(Path docsDir) {
        List<ExamQuestion> out = new ArrayList<>();
        try (Stream<Path> stream = Files.walk(docsDir)) {
            stream.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".md"))
                    .sorted()
                    .forEach(p -> {
                        try {
                            splitOneText(p.getFileName().toString(), Files.readString(p, StandardCharsets.UTF_8), out);
                        } catch (IOException e) {
                            System.out.println("[QuestionSplitter] 读取失败: " + p.getFileName() + " -> " + e.getMessage());
                        }
                    });
        } catch (IOException e) {
            throw new IllegalStateException("按题切分知识库失败: " + docsDir, e);
        }
        return out;
    }

    /** 按题切分内存试卷文本（供 MySQL 题库还原后使用，切分规则与文件入口完全一致） */
    public List<ExamQuestion> split(Map<String, String> fileTexts) {
        List<ExamQuestion> out = new ArrayList<>();
        fileTexts.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(e -> splitOneText(e.getKey(), e.getValue(), out));
        return out;
    }

    private void splitOneText(String fileName, String rawText, List<ExamQuestion> out) {
        String[] parts = fileName.replaceFirst("\\.md$", "").split("_");
        if (parts.length < 3 || !"北京".equals(parts[1]) || !parts[0].matches("20\\d{2}")) {
            return;
        }
        String year = parts[0];
        String subject = parts[2];
        ExamPaperParser paper = ExamPaperParser.parse(rawText);
        for (int no : paper.questionNumbers()) {
            ExamPaperParser.QuestionParts qp = paper.question(no);
            String stem = qp.stem();
            String answer = qp.answer();
            if (stem == null && answer == null) {
                continue;
            }
            String stemPart = stem == null ? "" : trim(stem, STEM_MAX_CHARS);
            String answerPart = answer == null ? "" : trim(answer, ANSWER_MAX_CHARS);
            String semanticText = ("YEAR " + year + " SUBJECT " + subject + " QUESTION " + no + "\n"
                    + stemPart + "\n" + answerPart).strip();
            out.add(new ExamQuestion(year, subject, fileName, no, stem, answer, semanticText));
        }
    }

    private static String trim(String s, int maxChars) {
        String t = s.strip();
        return t.length() <= maxChars ? t : t.substring(0, maxChars) + "…";
    }

    /** 单题切片结果：保留题干与答案原文，向量化用 semanticText */
    public record ExamQuestion(String year, String subject, String fileName, int questionNo,
                               String stem, String answer, String semanticText) {
    }
}

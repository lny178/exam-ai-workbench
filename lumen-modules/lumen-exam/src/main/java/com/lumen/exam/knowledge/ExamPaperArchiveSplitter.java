package com.lumen.exam.knowledge;

import com.lumen.exam.ai.rag.ExamPaperParser;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * 试卷「无损切块」工具：把一份原 md 切成「头部 header_text + N 个题块 stem_segment + 答案区 answer_section_text」。
 *
 * <p>为什么按原文行区间切而不是只存解析器抽出的题干？
 * 语文/英语阅读理解的材料位于题号行之前，题组材料夹在相邻题号之间；若只存抽取后的题干再拼回，
 * 材料顺序和位置就会改变。按行区间切分并保留换行，拼回后与原 md <b>逐字节相等</b>（每次切分强制校验）。
 * 这样从 MySQL 还原出来的文本喂给原有解析器/切片器，输出与读原 md 文件完全一致。
 */
public final class ExamPaperArchiveSplitter {

    private ExamPaperArchiveSplitter() {
    }

    /** 一题的入库切片 */
    public record QuestionSlice(int questionNo, int lineIndex, String stemSegment,
                                String stem, String answer, Integer pdfPage) {
    }

    /** 一份卷的入库切片 */
    public record PaperSlice(String fileName, int examYear, String subject,
                             String headerText, String answerSectionText, String mdSha256,
                             List<QuestionSlice> questions) {
        /** 按原顺序拼回完整试卷原文 */
        public String assembleText() {
            StringBuilder sb = new StringBuilder(headerText.length() + answerSectionText.length()
                    + questions.stream().mapToInt(q -> q.stemSegment().length()).sum());
            sb.append(headerText);
            int lastLine = -1;
            for (QuestionSlice q : questions) {
                if (q.lineIndex() == lastLine) {
                    continue; // 同一原文行被多个空号共享时只拼一次
                }
                sb.append(q.stemSegment());
                lastLine = q.lineIndex();
            }
            sb.append(answerSectionText);
            return sb.toString();
        }
    }

    /**
     * 把单份试卷 md 切为可入库结构（返回 null 表示非试卷文件，如 00_总览 说明文档）。
     * 切分后立即校验 assembleText() 与原文字节级一致，不一致直接抛异常。
     */
    public static PaperSlice split(String fileName, String raw) {
        String name = fileName.endsWith(".md") ? fileName.substring(0, fileName.length() - 3) : fileName;
        String[] parts = name.split("_");
        if (parts.length < 3 || !"北京".equals(parts[1]) || !parts[0].matches("20\\d{2}")) {
            return null;
        }
        int year = Integer.parseInt(parts[0]);
        String subject = parts[2];

        String[] lines = raw.split("\n", -1);
        // offsets[i] 表示第 i 行起始字符在 raw 中的下标；offsets[lines.length] = raw.length()
        int[] offsets = new int[lines.length + 1];
        int pos = 0;
        for (int i = 0; i < lines.length; i++) {
            offsets[i] = pos;
            pos += lines[i].length();
            if (i < lines.length - 1) {
                pos += 1; // 被 split 消费掉的 '\n'
            }
        }
        offsets[lines.length] = raw.length();

        // 直接对未 strip 的原文构造解析器，保证行号与 raw 下标一一对应
        ExamPaperParser parser = new ExamPaperParser(Arrays.asList(lines));
        record Anchor(int no, int lineIdx) {
        }
        List<Anchor> anchors = new ArrayList<>();
        for (int no : parser.questionNumbers()) {
            int idx = parser.questionStartLine(no);
            if (idx >= 0) {
                anchors.add(new Anchor(no, idx));
            }
        }
        anchors.sort(Comparator.comparingInt(Anchor::lineIdx).thenComparingInt(Anchor::no));
        List<Anchor> sorted = new ArrayList<>();
        List<Integer> distinctLines = new ArrayList<>();
        for (Anchor a : anchors) {
            sorted.add(a);
            if (distinctLines.isEmpty() || distinctLines.get(distinctLines.size() - 1) < a.lineIdx()) {
                distinctLines.add(a.lineIdx());
            }
        }

        ExamPaperParser cleanParser = ExamPaperParser.parse(raw);
        if (distinctLines.isEmpty()) {
            PaperSlice empty = new PaperSlice(fileName, year, subject, raw, "", sha256(raw), List.of());
            requireLossless(empty, raw);
            return empty;
        }

        int firstLine = distinctLines.get(0);
        int answerLine = parser.answerLine();
        if (answerLine <= firstLine || answerLine > lines.length) {
            answerLine = lines.length;
        }

        String headerText = raw.substring(0, offsets[firstLine]);
        // 英语语篇中两个空号可能落在同一行：每题仍各自一行入库（方便按题号查询），
        // stem_segment 存该起始行对应的原文段，拼回时同一 line_index 只取一次（见 ExamQuestionRepository）。
        List<QuestionSlice> questions = new ArrayList<>(sorted.size());
        for (Anchor a : sorted) {
            int linePos = distinctLines.indexOf(a.lineIdx());
            int endLine = linePos + 1 < distinctLines.size() ? distinctLines.get(linePos + 1) : answerLine;
            String segment = raw.substring(offsets[a.lineIdx()], offsets[endLine]);
            ExamPaperParser.QuestionParts qp = cleanParser.question(a.no());
            questions.add(new QuestionSlice(a.no(), a.lineIdx(), segment, qp.stem(), qp.answer(), null));
        }
        String answerSectionText = answerLine < lines.length ? raw.substring(offsets[answerLine]) : "";

        PaperSlice slice = new PaperSlice(fileName, year, subject, headerText, answerSectionText,
                sha256(raw), questions);
        requireLossless(slice, raw);
        return slice;
    }

    private static void requireLossless(PaperSlice slice, String raw) {
        if (!slice.assembleText().equals(raw)) {
            throw new IllegalStateException("试卷切块无法无损还原原文: " + slice.fileName());
        }
    }

    public static String sha256(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}

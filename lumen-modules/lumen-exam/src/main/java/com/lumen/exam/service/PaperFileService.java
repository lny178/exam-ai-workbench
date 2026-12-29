package com.lumen.exam.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 试卷 PDF 附件解析与定位：把「2024 年北京数学高考真题」这类提问映射到本地 PDF 文件，
 * 供 AiController 通过 SSE 的 paper 事件推给前端，渲染成可预览/下载的 PDF 卡片。
 */
@Service
public class PaperFileService {

    private final PaperStorage storage;

    /** 供单元测试使用，默认读取项目内的试卷目录 */
    public PaperFileService() {
        this(new PaperStorage());
    }

    @Autowired
    public PaperFileService(PaperStorage storage) {
        this.storage = storage;
    }

    /** 模块在平台内的访问前缀（平台 context-path 为 /，故使用 /exam/papers 避免与平台自带接口冲突） */
    static final String WEB_BASE = "/exam";

    private static final Pattern YEAR_PATTERN = Pattern.compile("(?<!\\d)(20\\d{2})(?!\\d)");
    /** 年份区间：如「2020到2024」「2020-2024」「2020至2024」，展开成中间的每一年 */
    private static final Pattern YEAR_RANGE_PATTERN = Pattern.compile("(20\\d{2})\\s*[-~—–至到]\\s*(20\\d{2})");
    /** 相对年份范围：近五年 / 最近 5 年 / 过去三年（与检索器口径一致：从今年往前推 N 年） */
    private static final Pattern RECENT_YEARS_PATTERN = Pattern.compile("(?:近|最近|过去)\\s*(\\d{1,2}|[一二两三四五六七八九十]{1,3})\\s*年");
    /** 未写年数、泛指全库的说法：历年 / 近几年 / 最近几年 */
    private static final Pattern WHOLE_LIBRARY_PATTERN = Pattern.compile("(历年|所有年份|全部年份|各年份|近几年|最近几年|近年)");
    /** 知识库实际收录的年份范围（PDF 文件只覆盖 2017—2026） */
    private static final int LIBRARY_MIN_YEAR = 2017;
    private static final int LIBRARY_MAX_YEAR = 2026;
    private static final Pattern PAPER_ASK = Pattern.compile(".*(试卷|真题|试题|原卷|卷子|考卷|高考卷|考题|真题卷|高考试卷).*");

    /**
     * 纯「年份 + 科目」查询（如「2026北京语文」「2026年北京语文卷」「2026北京高考数学真题」）：
     * 用户只是要看这套卷子，直接推 PDF 卡片，不再让大模型把整卷内容吐成文字。
     * 带题号/作文/阅读等额外诉求的提问（如「2026北京语文第8题」「2026北京语文作文」）不会命中。
     */
    private static final Pattern BARE_PAPER_QUERY = Pattern.compile(
            "^\\s*(20\\d{2})\\s*年?\\s*(?:北京)?\\s*(?:高考)?\\s*"
                    + "(数学文|数学理|语文|数学|英语|物理|化学|生物|政治|历史|地理|文综|理综)"
                    + "\\s*(?:高考)?\\s*(?:真题|试卷|原卷|试题|真题卷|卷子|卷)?\\s*$");

    /** 单次最多直接推送的 PDF 卡片数；超过时交给大模型给出友好提示，避免聊天框被卡片刷屏 */
    public static final int MAX_CARDS_PER_ASK = 5;

    private static final List<String> PRE_SUBJECTS = List.of("语文", "数学文", "数学理", "英语", "文综", "理综");
    private static final List<String> POST_SUBJECTS = List.of("语文", "数学", "英语", "物理", "化学", "生物", "政治", "历史", "地理");
    private static final Set<String> ALL_SUBJECTS = Set.of(
            "语文", "数学", "数学文", "数学理", "英语", "物理", "化学", "生物", "政治", "历史", "地理", "文综", "理综");

    public record PaperLink(int year, String subject, String fileName, String previewUrl, String downloadUrl) {
    }

    /** 用户是否明确在索要试卷 / 真题（即便没解析出年份，也由大模型友好反问或说明未收录） */
    public boolean isPaperAsk(String message) {
        return message != null && !message.isBlank() && PAPER_ASK.matcher(message).matches();
    }

    /**
     * 从用户消息中解析年份（支持多个年份与年份区间）、科目与「要试卷」意图，
     * 返回命中的 PDF 附件列表（按年份升序、去重）。是否展示、超过上限如何提示由调用方决定。
     */
    public List<PaperLink> resolve(String message) {
        if (message == null || message.isBlank()) {
            return List.of();
        }
        if (!isPaperAsk(message) && !BARE_PAPER_QUERY.matcher(message.trim()).matches()) {
            return List.of();
        }
        Set<Integer> years = extractYears(message);
        if (years.isEmpty()) {
            return List.of();
        }
        List<PaperLink> links = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (int year : years) {
            for (String subject : extractSubjects(message, year)) {
                if (!seen.add(year + "|" + subject)) {
                    continue;
                }
                findPdf(year, subject).ifPresent(path -> links.add(new PaperLink(
                        year, subject, path.getFileName().toString(),
                        buildUrl(year, subject, false), buildUrl(year, subject, true))));
            }
        }
        return links;
    }

    /** 按年份 + 科目定位本地 PDF；科目做白名单校验，防路径穿越 */
    public Optional<Path> findPdf(int year, String subject) {
        if (year < 2010 || year > 2030 || subject == null || !ALL_SUBJECTS.contains(subject)) {
            return Optional.empty();
        }
        Path path;
        String fileName = year + "_北京_" + subject + ".pdf";
        if (year <= 2019) {
            if (!PRE_SUBJECTS.contains(subject)) {
                return Optional.empty();
            }
            path = storage.preDir().resolve(fileName);
        } else {
            if (!POST_SUBJECTS.contains(subject)) {
                return Optional.empty();
            }
            path = storage.postDir().resolve(subject).resolve(fileName);
        }
        return Files.isRegularFile(path) ? Optional.of(path) : Optional.empty();
    }

    private String buildUrl(int year, String subject, boolean download) {
        String encoded = URLEncoder.encode(subject, StandardCharsets.UTF_8).replace("+", "%20");
        return WEB_BASE + "/papers/" + year + "/" + encoded + (download ? "?download=true" : "");
    }

    private Set<Integer> extractYears(String q) {
        Set<Integer> years = new TreeSet<>();
        Matcher m = YEAR_PATTERN.matcher(q);
        while (m.find()) {
            int y = Integer.parseInt(m.group(1));
            if (y >= 2010 && y <= 2030) {
                years.add(y);
            }
        }
        // 年份区间：2020到2024 / 2020-2024 / 2020至2024 → 展开中间每一年
        Matcher rm = YEAR_RANGE_PATTERN.matcher(q);
        while (rm.find()) {
            int y1 = Integer.parseInt(rm.group(1));
            int y2 = Integer.parseInt(rm.group(2));
            if (y1 <= y2 && y2 - y1 <= 15) {
                for (int y = Math.max(y1, 2010); y <= Math.min(y2, 2030); y++) {
                    years.add(y);
                }
            }
        }
        // 相对年份以知识库最新年份为基准（2026 年内就是今年；之后也稳定停在库内最后一年）
        int now = Math.min(Math.max(LocalDate.now().getYear(), LIBRARY_MIN_YEAR), LIBRARY_MAX_YEAR);
        if (years.isEmpty()) {
            // 相对年份范围：近 N 年 → 从今年往前推 N 年，如「近五年」→ 2022—2026
            Matcher recent = RECENT_YEARS_PATTERN.matcher(q);
            if (recent.find()) {
                int count = parseYearCount(recent.group(1));
                if (count >= 1 && count <= 20) {
                    for (int y = Math.max(now - count + 1, LIBRARY_MIN_YEAR); y <= now; y++) {
                        years.add(y);
                    }
                }
            }
        }
        if (years.isEmpty() && WHOLE_LIBRARY_PATTERN.matcher(q).find()) {
            // 历年 / 近几年：展开为知识库收录的全部年份 2017—2026
            for (int y = LIBRARY_MIN_YEAR; y <= now; y++) {
                years.add(y);
            }
        }
        if (years.isEmpty()) {
            // 单点相对年份：去年 / 今年 / 前年
            if (q.contains("去年")) {
                years.add(now - 1);
            }
            if (q.contains("今年")) {
                years.add(now);
            }
            if (q.contains("前年")) {
                years.add(now - 2);
            }
        }
        return years;
    }

    /** 解析年数：支持阿拉伯数字（5）与中文数字（五、十五、二十） */
    private static int parseYearCount(String raw) {
        if (raw == null || raw.isEmpty()) {
            return -1;
        }
        if (raw.chars().allMatch(Character::isDigit)) {
            try {
                return Integer.parseInt(raw);
            } catch (NumberFormatException e) {
                return -1;
            }
        }
        String digits = "零一二三四五六七八九";
        int result = 0;
        int current = 0;
        for (char c : raw.toCharArray()) {
            if (c == '十') {
                result += (current == 0 ? 1 : current) * 10;
                current = 0;
            } else if (c == '两') {
                current = 2;
            } else {
                int d = digits.indexOf(c);
                if (d < 0) {
                    return -1;
                }
                current = d;
            }
        }
        return result + current;
    }

    private List<String> extractSubjects(String q, int year) {
        Set<String> subjects = new LinkedHashSet<>();
        if (q.contains("文科综合") || q.contains("文综")) {
            subjects.add("文综");
        }
        if (q.contains("理科综合") || q.contains("理综")) {
            subjects.add("理综");
        }
        if (q.contains("文科数学") || q.contains("数学文") || q.contains("数学（文）") || q.contains("数学(文)") || q.contains("文数")) {
            subjects.add("数学文");
        }
        if (q.contains("理科数学") || q.contains("数学理") || q.contains("数学（理）") || q.contains("数学(理)") || q.contains("理数")) {
            subjects.add("数学理");
        }
        for (String s : POST_SUBJECTS) {
            if (!s.equals("数学") && q.contains(s)) {
                subjects.add(s);
            }
        }
        if (subjects.isEmpty() && q.contains("数学")) {
            if (year >= 2020) {
                subjects.add("数学");
            } else {
                subjects.add("数学文");
                subjects.add("数学理");
            }
        }
        if (subjects.isEmpty()) {
            return year <= 2019 ? PRE_SUBJECTS : POST_SUBJECTS;
        }
        return new ArrayList<>(subjects);
    }
}

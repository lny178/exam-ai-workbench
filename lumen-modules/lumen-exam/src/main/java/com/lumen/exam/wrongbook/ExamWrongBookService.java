package com.lumen.exam.wrongbook;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lumen.exam.wrongbook.domain.ExamWrongBook;
import com.lumen.exam.wrongbook.domain.WrongBookItem;
import com.lumen.exam.wrongbook.mapper.ExamWrongBookMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 错题本业务。
 *
 * <p>设计要点（业务视角）：</p>
 * <ol>
 *   <li>按「访问者标识」隔离：高考模块免登录，登录用户按令牌摘要、匿名访客按 IP+UA 摘要，各看各的；</li>
 *   <li>同一题重复答错只累加 wrong_count 并刷新时间，不产生重复条目（唯一索引 + 先查后写兜底）；</li>
 *   <li>交卷一次最多 10 题，采用「一次 IN 查询 + 逐题写」的模式，读只打一次库，写量与题量同阶，
 *       不做全表扫描，也不会因为逐题查询产生 N+1；</li>
 *   <li>题干/选项/答案存快照，题库后续改版不影响历史错题的复习与讲解。</li>
 * </ol>
 */
@Service
public class ExamWrongBookService {

    private static final Logger log = LoggerFactory.getLogger(ExamWrongBookService.class);

    /** 单次上报的错题上限：一次组卷 10 题，留一倍冗余即可挡住异常请求 */
    private static final int MAX_ITEMS_PER_SUBMIT = 30;
    private static final int MAX_STEM_CHARS = 4_000;
    private static final int MAX_EXPLANATION_CHARS = 8_000;
    private static final int MAX_PAGE_SIZE = 50;

    private final ExamWrongBookMapper mapper;
    private final ObjectMapper objectMapper;

    public ExamWrongBookService(ExamWrongBookMapper mapper, ObjectMapper objectMapper) {
        this.mapper = mapper;
        this.objectMapper = objectMapper;
    }

    /**
     * 交卷后上报错题：存在则累加次数并刷新答案，不存在则新增。
     *
     * @return 实际新增的条目数（更新已有条目不计数）
     */
    @Transactional(rollbackFor = Exception.class)
    public int submit(String ownerKey, List<WrongBookItem> items) {
        if (ownerKey == null || ownerKey.isBlank() || items == null || items.isEmpty()) {
            return 0;
        }
        Map<String, WrongBookItem> normalized = normalize(items);
        if (normalized.isEmpty()) {
            return 0;
        }
        List<ExamWrongBook> existing = mapper.selectList(Wrappers.<ExamWrongBook>lambdaQuery()
            .eq(ExamWrongBook::getOwnerKey, ownerKey)
            .in(ExamWrongBook::getQuestionKey, normalized.keySet()));
        Map<String, ExamWrongBook> byKey = existing.stream()
            .collect(Collectors.toMap(ExamWrongBook::getQuestionKey, Function.identity(), (a, b) -> a));

        LocalDateTime now = LocalDateTime.now();
        int inserted = 0;
        for (Map.Entry<String, WrongBookItem> entry : normalized.entrySet()) {
            WrongBookItem item = entry.getValue();
            ExamWrongBook row = byKey.get(entry.getKey());
            if (row == null) {
                mapper.insert(newRow(ownerKey, entry.getKey(), item, now));
                inserted++;
            } else {
                mapper.updateById(refreshRow(row, item, now));
            }
        }
        return inserted;
    }

    /** 分页列表：mastered 传 null 查全部，0 只查未掌握，1 只查已掌握 */
    public Map<String, Object> list(String ownerKey, int pageNum, int pageSize, Integer mastered) {
        int size = Math.min(Math.max(pageSize, 1), MAX_PAGE_SIZE);
        int current = Math.max(pageNum, 1);
        Page<ExamWrongBook> page = mapper.selectPage(new Page<>(current, size),
            Wrappers.<ExamWrongBook>lambdaQuery()
                .eq(ExamWrongBook::getOwnerKey, ownerKey)
                .eq(mastered != null, ExamWrongBook::getMastered, mastered)
                .orderByDesc(ExamWrongBook::getLastWrongTime));
        List<Map<String, Object>> rows = new ArrayList<>(page.getRecords().size());
        for (ExamWrongBook row : page.getRecords()) {
            rows.add(toVo(row));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("records", rows);
        result.put("total", page.getTotal());
        result.put("pageNum", page.getCurrent());
        result.put("pageSize", page.getSize());
        result.put("pages", page.getPages());
        return result;
    }

    /** 统计：总览 + 按科目分布，用于抽屉头部的"待复习 N 题"和科目筛选 */
    public Map<String, Object> stats(String ownerKey) {
        List<ExamWrongBook> all = mapper.selectList(Wrappers.<ExamWrongBook>lambdaQuery()
            .select(ExamWrongBook::getSubject, ExamWrongBook::getMastered)
            .eq(ExamWrongBook::getOwnerKey, ownerKey));
        long total = all.size();
        long unmastered = all.stream().filter(r -> r.getMastered() == null || r.getMastered() == 0).count();
        Map<String, Long> bySubject = all.stream()
            .filter(r -> r.getSubject() != null)
            .collect(Collectors.groupingBy(ExamWrongBook::getSubject, LinkedHashMap::new, Collectors.counting()));
        List<Map<String, Object>> subjects = bySubject.entrySet().stream()
            .map(e -> Map.<String, Object>of("subject", e.getKey(), "count", e.getValue()))
            .toList();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", total);
        result.put("unmastered", unmastered);
        result.put("mastered", total - unmastered);
        result.put("subjects", subjects);
        return result;
    }

    /** 标记已掌握 / 取消掌握 */
    public boolean markMastered(String ownerKey, Long id, boolean mastered) {
        int rows = mapper.update(null, Wrappers.<ExamWrongBook>lambdaUpdate()
            .eq(ExamWrongBook::getId, id)
            .eq(ExamWrongBook::getOwnerKey, ownerKey)
            .set(ExamWrongBook::getMastered, mastered ? 1 : 0)
            .set(ExamWrongBook::getUpdateTime, LocalDateTime.now()));
        return rows > 0;
    }

    /** 删除自己的错题；带 owner_key 条件，避免猜 id 删别人的 */
    public boolean remove(String ownerKey, Long id) {
        int rows = mapper.delete(Wrappers.<ExamWrongBook>lambdaQuery()
            .eq(ExamWrongBook::getId, id)
            .eq(ExamWrongBook::getOwnerKey, ownerKey));
        return rows > 0;
    }

    private Map<String, WrongBookItem> normalize(List<WrongBookItem> items) {
        Map<String, WrongBookItem> out = new LinkedHashMap<>();
        for (WrongBookItem item : items) {
            if (item == null) {
                continue;
            }
            String key = resolveKey(item);
            if (key == null) {
                continue;
            }
            out.putIfAbsent(key, item);
            if (out.size() >= MAX_ITEMS_PER_SUBMIT) {
                break;
            }
        }
        return out;
    }

    /** 题目主键：优先用组卷下发的 id，缺失时用 年-科目-题号 拼接，仍不完整则丢弃（脏数据不入库） */
    private static String resolveKey(WrongBookItem item) {
        String key = trimToNull(item.questionKey());
        if (key != null) {
            return key.length() <= 64 ? key : key.substring(0, 64);
        }
        String subject = trimToNull(item.subject());
        if (item.year() == null || subject == null || item.questionNo() == null) {
            return null;
        }
        String generated = item.year() + "-" + subject + "-" + item.questionNo();
        return generated.length() <= 64 ? generated : null;
    }

    private ExamWrongBook newRow(String ownerKey, String questionKey, WrongBookItem item, LocalDateTime now) {
        ExamWrongBook row = new ExamWrongBook();
        row.setOwnerKey(ownerKey);
        row.setQuestionKey(questionKey);
        fillSnapshot(row, item);
        row.setWrongCount(1);
        row.setMastered(0);
        row.setLastWrongTime(now);
        row.setCreateTime(now);
        row.setUpdateTime(now);
        return row;
    }

    private ExamWrongBook refreshRow(ExamWrongBook row, WrongBookItem item, LocalDateTime now) {
        row.setWrongCount((row.getWrongCount() == null ? 0 : row.getWrongCount()) + 1);
        row.setMastered(0);
        row.setLastWrongTime(now);
        row.setUpdateTime(now);
        // 快照只在本次上报更完整时更新，避免用空值覆盖历史有效题干
        if (trimToNull(item.stem()) != null) {
            row.setStem(truncate(item.stem(), MAX_STEM_CHARS));
        }
        if (item.options() != null && !item.options().isEmpty()) {
            row.setOptionsJson(writeOptions(item.options()));
        }
        if (trimToNull(item.explanation()) != null) {
            row.setExplanation(truncate(item.explanation(), MAX_EXPLANATION_CHARS));
        }
        row.setMyAnswer(label(item.chosenIndex()));
        row.setCorrectAnswer(label(item.correctIndex()));
        if (item.year() != null) {
            row.setExamYear(item.year());
        }
        if (trimToNull(item.subject()) != null) {
            row.setSubject(truncate(item.subject(), 32));
        }
        if (item.questionNo() != null) {
            row.setQuestionNo(item.questionNo());
        }
        return row;
    }

    private void fillSnapshot(ExamWrongBook row, WrongBookItem item) {
        row.setExamYear(item.year() == null ? 0 : item.year());
        row.setSubject(truncate(item.subject() == null ? "未知" : item.subject(), 32));
        row.setQuestionNo(item.questionNo() == null ? 0 : item.questionNo());
        row.setStem(truncate(item.stem(), MAX_STEM_CHARS));
        row.setOptionsJson(item.options() == null || item.options().isEmpty() ? null : writeOptions(item.options()));
        row.setMyAnswer(label(item.chosenIndex()));
        row.setCorrectAnswer(label(item.correctIndex()));
        row.setExplanation(truncate(item.explanation(), MAX_EXPLANATION_CHARS));
    }

    private Map<String, Object> toVo(ExamWrongBook row) {
        Map<String, Object> vo = new LinkedHashMap<>();
        vo.put("id", row.getId());
        vo.put("questionKey", row.getQuestionKey());
        vo.put("year", row.getExamYear());
        vo.put("subject", row.getSubject());
        vo.put("questionNo", row.getQuestionNo());
        vo.put("stem", row.getStem());
        vo.put("options", readOptions(row.getOptionsJson()));
        vo.put("myAnswer", row.getMyAnswer());
        vo.put("correctAnswer", row.getCorrectAnswer());
        vo.put("explanation", row.getExplanation());
        vo.put("wrongCount", row.getWrongCount());
        vo.put("mastered", row.getMastered() != null && row.getMastered() == 1);
        vo.put("lastWrongTime", row.getLastWrongTime());
        return vo;
    }

    private String writeOptions(List<String> options) {
        try {
            return objectMapper.writeValueAsString(options);
        } catch (Exception e) {
            log.warn("[WrongBook] 选项序列化失败，按空处理: {}", e.toString());
            return null;
        }
    }

    private List<String> readOptions(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<List<String>>() {
            });
        } catch (Exception e) {
            log.warn("[WrongBook] 选项快照解析失败，按空处理: {}", e.toString());
            return List.of();
        }
    }

    /** 下标转选项字母（0→A），越界返回 null，避免存进 "?" 这种脏数据 */
    private static String label(Integer index) {
        if (index == null || index < 0 || index > 25) {
            return null;
        }
        return String.valueOf((char) ('A' + index));
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.strip();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}

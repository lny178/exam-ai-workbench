package com.lumen.exam.wrongbook.domain;

import java.util.List;

/**
 * 交卷时上报的一道错题（字段与 /exam/quiz/generate 下发的题目结构对齐，避免前端做二次映射）。
 *
 * @param questionKey  题目标识，如 2017-数学文-3；为空时由 年-科目-题号 兜底生成
 * @param stem         题干文本
 * @param options      选项文本列表，顺序即 A/B/C/D
 * @param chosenIndex  我选的选项下标（0 起，未选为 null）
 * @param correctIndex 正确选项下标（0 起）
 * @param explanation  逐题解析文本
 */
public record WrongBookItem(Integer year,
                            String subject,
                            Integer questionNo,
                            String questionKey,
                            String stem,
                            List<String> options,
                            Integer chosenIndex,
                            Integer correctIndex,
                            String explanation) {
}

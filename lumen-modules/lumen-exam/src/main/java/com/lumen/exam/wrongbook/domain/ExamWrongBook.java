package com.lumen.exam.wrongbook.domain;

import java.time.LocalDateTime;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 错题本条目：某位访客答错的一道真题。
 *
 * <p>表上没有 tenant_id / del_flag，因此对应的 Mapper 显式忽略平台的租户插件（见
 * {@code ExamWrongBookMapper#class} 上的注解），删除为物理删除——错题本条目本身就是"用户自己删掉的垃圾数据"，
 * 留逻辑删除反而会继续占用唯一索引。</p>
 */
@Data
@TableName("exam_wrong_book")
public class ExamWrongBook {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /** 访问者标识（令牌摘要或匿名 IP+UA 摘要），与 ExamClientKey 保持一致 */
    private String ownerKey;

    /** 题目标识，如 2017-数学文-3 */
    private String questionKey;

    private Integer examYear;

    private String subject;

    private Integer questionNo;

    /** 题干快照：题库改版后历史错题仍可原样复习 */
    private String stem;

    /** 选项快照（JSON 数组，元素为选项文本，顺序即 A/B/C/D） */
    private String optionsJson;

    private String myAnswer;

    private String correctAnswer;

    private String explanation;

    private Integer wrongCount;

    /** 0 未掌握，1 已掌握 */
    private Integer mastered;

    private LocalDateTime lastWrongTime;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}

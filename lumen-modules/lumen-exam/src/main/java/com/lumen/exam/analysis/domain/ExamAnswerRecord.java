package com.lumen.exam.analysis.domain;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * 一条答题记录：某位访客在某天对某一道真题的判分结果。
 *
 * <p>和错题本的区别：错题本只留答错的，用于复习；这里留全部（含答对的），
 * 因为算正确率、题量、科目分布都需要分母。判分结果原本只活在前端内存里，
 * 关掉页面就没了，落这张表之后才有可分析的历史。</p>
 *
 * <p>唯一键是「访客 + 年份 + 科目 + 题号 + 做题日期」，同一天重复上传同一道题
 * 只覆盖最后一次结果，不会把题量统计刷爆。</p>
 */
@Data
@TableName("exam_answer_record")
public class ExamAnswerRecord {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /** 访问者标识（令牌摘要或匿名 IP+UA 摘要），与 ExamClientKey 一致 */
    private String ownerKey;

    private Integer examYear;

    private String subject;

    private Integer questionNo;

    private String studentAnswer;

    private String correctAnswer;

    /** 1 正确 / 0 错误 */
    private Integer isCorrect;

    private BigDecimal score;

    private BigDecimal fullScore;

    /** 做题日期，按天聚合用 */
    private LocalDate answerDate;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}

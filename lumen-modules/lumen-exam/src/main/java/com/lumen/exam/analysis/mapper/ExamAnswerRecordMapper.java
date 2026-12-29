package com.lumen.exam.analysis.mapper;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.lumen.exam.analysis.domain.ExamAnswerRecord;

/**
 * 答题记录 Mapper。
 *
 * <p>和错题本一样要忽略平台租户插件：表上没有 tenant_id，不忽略会被自动拼列名直接报错。
 * 数据隔离由 owner_key 条件保证。</p>
 *
 * <p>聚合查询直接写在注解里，不绕 Service 做内存统计——正确率、科目分布都是
 * 「全表按条件分组」的活，交给数据库比把几万行捞进 JVM 更合适。</p>
 */
@InterceptorIgnore(tenantLine = "true")
public interface ExamAnswerRecordMapper extends BaseMapper<ExamAnswerRecord> {

    /** 同人同日同题只保留最后一次判分，重复上传只更新不新增 */
    @Insert("""
            INSERT INTO exam_answer_record
                (owner_key, exam_year, subject, question_no, student_answer, correct_answer,
                 is_correct, score, full_score, answer_date, create_time, update_time)
            VALUES
                (#{ownerKey}, #{examYear}, #{subject}, #{questionNo}, #{studentAnswer}, #{correctAnswer},
                 #{isCorrect}, #{score}, #{fullScore}, #{answerDate}, NOW(), NOW())
            ON DUPLICATE KEY UPDATE
                student_answer = VALUES(student_answer),
                correct_answer = VALUES(correct_answer),
                is_correct = VALUES(is_correct),
                score = VALUES(score),
                full_score = VALUES(full_score),
                update_time = NOW()
            """)
    int upsert(ExamAnswerRecord record);

    /** 个人总体：题量、答对数、得分与满分 */
    @Select("""
            SELECT COUNT(*) AS total,
                   COALESCE(SUM(is_correct), 0) AS correct_count,
                   COALESCE(SUM(score), 0) AS total_score,
                   COALESCE(SUM(full_score), 0) AS full_score
              FROM exam_answer_record
             WHERE owner_key = #{ownerKey}
            """)
    Map<String, Object> summaryByOwner(@Param("ownerKey") String ownerKey);

    /** 个人按科目分布 */
    @Select("""
            SELECT subject,
                   COUNT(*) AS total,
                   COALESCE(SUM(is_correct), 0) AS correct_count
              FROM exam_answer_record
             WHERE owner_key = #{ownerKey}
             GROUP BY subject
             ORDER BY total DESC
            """)
    List<Map<String, Object>> subjectStatsByOwner(@Param("ownerKey") String ownerKey);

    /** 个人最近若干天的作答趋势 */
    @Select("""
            SELECT answer_date AS answer_date,
                   COUNT(*) AS total,
                   COALESCE(SUM(is_correct), 0) AS correct_count
              FROM exam_answer_record
             WHERE owner_key = #{ownerKey} AND answer_date >= #{since}
             GROUP BY answer_date
             ORDER BY answer_date
            """)
    List<Map<String, Object>> dailyStatsByOwner(@Param("ownerKey") String ownerKey,
                                                @Param("since") LocalDate since);

    /** 个人按试卷年份分布，看刷题集中在哪几年 */
    @Select("""
            SELECT exam_year,
                   COUNT(*) AS total,
                   COALESCE(SUM(is_correct), 0) AS correct_count
              FROM exam_answer_record
             WHERE owner_key = #{ownerKey}
             GROUP BY exam_year
             ORDER BY exam_year DESC
            """)
    List<Map<String, Object>> yearStatsByOwner(@Param("ownerKey") String ownerKey);

    /** 全站总体：答题人数、题量、正确数、得分 */
    @Select("""
            SELECT COUNT(DISTINCT owner_key) AS owner_count,
                   COUNT(*) AS total,
                   COALESCE(SUM(is_correct), 0) AS correct_count,
                   COALESCE(SUM(score), 0) AS total_score,
                   COALESCE(SUM(full_score), 0) AS full_score
              FROM exam_answer_record
            """)
    Map<String, Object> globalSummary();

    /** 全站按科目分布 */
    @Select("""
            SELECT subject,
                   COUNT(*) AS total,
                   COALESCE(SUM(is_correct), 0) AS correct_count,
                   COUNT(DISTINCT owner_key) AS owner_count
              FROM exam_answer_record
             GROUP BY subject
             ORDER BY total DESC
            """)
    List<Map<String, Object>> globalSubjectStats();

    /** 全站最近若干天趋势 */
    @Select("""
            SELECT answer_date AS answer_date,
                   COUNT(*) AS total,
                   COALESCE(SUM(is_correct), 0) AS correct_count,
                   COUNT(DISTINCT owner_key) AS owner_count
              FROM exam_answer_record
             WHERE answer_date >= #{since}
             GROUP BY answer_date
             ORDER BY answer_date
            """)
    List<Map<String, Object>> globalDailyStats(@Param("since") LocalDate since);

    /** 全站按试卷年份分布 */
    @Select("""
            SELECT exam_year,
                   COUNT(*) AS total,
                   COALESCE(SUM(is_correct), 0) AS correct_count
              FROM exam_answer_record
             GROUP BY exam_year
             ORDER BY exam_year DESC
            """)
    List<Map<String, Object>> globalYearStats();
}

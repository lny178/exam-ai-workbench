-- 答题记录表：判分结果落库，供个人能力分析和全局学情分析
-- 与 exam_wrong_book 的区别：错题本只存错的，这里存每一次判分的全部题（含对的），
-- 才能算正确率、题量、科目分布这些分析指标
CREATE TABLE IF NOT EXISTS `exam_answer_record` (
  `id`             BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
  `owner_key`      VARCHAR(64)  NOT NULL COMMENT '访问者标识（令牌摘要或匿名 IP+UA 摘要），与 ExamClientKey 一致',
  `exam_year`      INT          NOT NULL COMMENT '试卷年份',
  `subject`        VARCHAR(32)  NOT NULL COMMENT '科目',
  `question_no`    INT          NOT NULL COMMENT '题号',
  `student_answer` VARCHAR(64)  DEFAULT '' COMMENT '学生答案',
  `correct_answer` VARCHAR(64)  DEFAULT '' COMMENT '标准答案',
  `is_correct`     TINYINT      NOT NULL DEFAULT 0 COMMENT '1 正确 / 0 错误',
  `score`          DECIMAL(6,1) NOT NULL DEFAULT 0 COMMENT '得分',
  `full_score`     DECIMAL(6,1) NOT NULL DEFAULT 0 COMMENT '满分',
  `answer_date`    DATE         NOT NULL COMMENT '做题日期，按天聚合用',
  `create_time`    DATETIME     NOT NULL COMMENT '首次判分时间',
  `update_time`    DATETIME     NOT NULL COMMENT '最近一次判分时间',
  PRIMARY KEY (`id`),
  -- 同一个人同一天同一道题只保留最后一次判分结果，重复上传不会把统计刷爆
  UNIQUE KEY `uk_owner_question_date` (`owner_key`, `exam_year`, `subject`, `question_no`, `answer_date`),
  KEY `idx_owner_date` (`owner_key`, `answer_date`),
  KEY `idx_date` (`answer_date`),
  KEY `idx_subject` (`subject`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='答题记录';

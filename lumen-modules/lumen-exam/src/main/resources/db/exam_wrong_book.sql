-- 高考错题本：按「访问者」维度沉淀答错的真题，供复习与针对性讲解。
-- 说明：
--   1. owner_key 与后端 ExamClientKey 一致（登录用户取令牌摘要，匿名访客取 IP+UA 摘要），
--      这样高考模块保持免登录可用，同时每个人的错题互不可见；
--   2. question_key 用组卷接口下发的题目 ID（如 2017-数学文-3），同一个人重复答错同一题只累加次数，
--      不会刷出一堆重复条目；
--   3. 题干/选项/答案存快照：题库后续重新导入或改版，历史错题仍可原样复习。
CREATE TABLE IF NOT EXISTS `exam_wrong_book`
(
    `id`              bigint       NOT NULL AUTO_INCREMENT COMMENT '主键',
    `owner_key`       varchar(64)  NOT NULL COMMENT '访问者标识（令牌摘要或匿名 IP+UA 摘要）',
    `question_key`    varchar(64)  NOT NULL COMMENT '题目标识，如 2017-数学文-3',
    `exam_year`       int          NOT NULL COMMENT '年份',
    `subject`         varchar(32)  NOT NULL COMMENT '科目',
    `question_no`     int          NOT NULL COMMENT '题号',
    `stem`            text COMMENT '题干快照',
    `options_json`    text COMMENT '选项快照 JSON',
    `my_answer`       varchar(64)  DEFAULT NULL COMMENT '我的答案',
    `correct_answer`  varchar(64)  DEFAULT NULL COMMENT '正确答案',
    `explanation`     text COMMENT '解析快照',
    `wrong_count`     int          NOT NULL DEFAULT 1 COMMENT '累计答错次数',
    `mastered`        tinyint      NOT NULL DEFAULT 0 COMMENT '是否已掌握：0 未掌握 1 已掌握',
    `last_wrong_time` datetime     NOT NULL COMMENT '最近一次答错时间',
    `create_time`     datetime     NOT NULL COMMENT '首次答错时间',
    `update_time`     datetime     NOT NULL COMMENT '更新时间',
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_owner_question` (`owner_key`, `question_key`),
    KEY `idx_owner_state` (`owner_key`, `mastered`, `last_wrong_time`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='高考真题错题本';

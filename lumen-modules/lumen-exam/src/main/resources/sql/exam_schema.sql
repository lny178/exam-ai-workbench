-- 高考真题题库表（在 Lumen 数据库 ruoyi-ai 内执行，表名前缀 exam_，不改动平台任何已有表）
-- 设计要点：
--   exam_paper 保存「首题前的原文 header_text」与「答案区完整原文 answer_section_text」
--   exam_question 保存「每道题在原 md 中的完整原始段落 stem_segment」并按 line_index 排序
--   因此按顺序拼接 header_text + 各题 stem_segment + answer_section_text 必然与原 md 文件逐字节一致。

CREATE TABLE IF NOT EXISTS exam_paper (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
    exam_year INT NOT NULL COMMENT '年份',
    subject VARCHAR(32) NOT NULL COMMENT '科目（含数学文/数学理/文综/理综）',
    file_name VARCHAR(128) NOT NULL COMMENT '原 md 文件名，如 2025_北京_数学.md',
    header_text LONGTEXT NOT NULL COMMENT '第一题题号行之前的全部原文',
    answer_section_text LONGTEXT NOT NULL COMMENT '参考答案区完整原文（含分隔标题）',
    md_sha256 VARCHAR(64) NOT NULL COMMENT '原 md 全文 SHA-256 指纹，用于向量缓存失效判断',
    question_count INT NOT NULL COMMENT '识别到的题目数',
    PRIMARY KEY (id),
    UNIQUE KEY uk_exam_paper (exam_year, subject)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='高考原卷元数据与试卷头尾原文表';

CREATE TABLE IF NOT EXISTS exam_question (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '主键',
    exam_year INT NOT NULL COMMENT '年份',
    subject VARCHAR(32) NOT NULL COMMENT '科目',
    question_no INT NOT NULL COMMENT '题号',
    line_index INT NOT NULL COMMENT '该题题号行在原 md 中的行下标（从0开始），用于按原文顺序还原',
    stem_segment LONGTEXT NOT NULL COMMENT '该题在原 md 中的完整段落（含材料/选项/换行，用于无损还原）',
    stem TEXT COMMENT '解析器抽取的题干（后台查看/搜索用）',
    answer LONGTEXT COMMENT '解析器抽取的参考答案与解析（后台查看/检索展示用）',
    pdf_page INT DEFAULT NULL COMMENT '题号在原卷 PDF 中的页码（从1开始，来自 page-index）',
    PRIMARY KEY (id),
    UNIQUE KEY uk_exam_question (exam_year, subject, question_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='高考题库单题表';

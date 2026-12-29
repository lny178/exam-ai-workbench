-- ============================================================================
-- 聊天表索引补齐（2026-12-25）
-- 背景：chat_message / chat_session 建表时只有主键，没有任何二级索引。
--       而这两个表是"只增不减"的大表（每条聊天记录一行），下面这些查询每天都在跑：
--         1) PersistentChatMemoryStore -> getMessagesBySessionId:
--            WHERE tenant_id=? AND session_id=? ORDER BY id        <- 全表扫描 + filesort
--         2) 会话列表：WHERE tenant_id=? AND user_id=? ORDER BY id  <- 全表扫描 + filesort
--         3) 删除会话：DELETE ... WHERE session_id=?                <- 全表扫描
--         4) 管理端导出：WHERE tenant_id=? AND user_id=?            <- 全表扫描
--       数据量到百万级后，单次"打开会话"就会拖到几百毫秒以上，且越用越慢。
--
-- 设计说明（对应索引设计原则）：
--   * 组合索引最左列放 tenant_id：项目开了多租户插件，每条 SQL 都会被追加
--     tenant_id = ?，它实际是"等值条件里区分度最高、且必带"的那一列。
--   * 第二列放业务过滤列（session_id / user_id），第三列放排序列（id），
--     这样 WHERE 用前两列定位、ORDER BY 直接复用索引顺序，不需要额外排序。
--   * 没有为 model_name（模糊查询、低区分度）和 total_tokens（几乎全 0）建索引：
--     这两列建了也用不上，只会增加写入成本。
--
-- 执行方式：在 ruoyi-ai 库中执行一次（MySQL 8.0 不支持 CREATE INDEX IF NOT EXISTS，
--          重复执行会报 1061 Duplicate key name，属正常现象，可忽略）。
-- 回滚：见文件末尾注释掉的 DROP INDEX 语句。
-- ============================================================================

-- 1) 按会话拉历史消息 / 删除会话：等值 session_id + 按 id 排序
ALTER TABLE `chat_message`
    ADD INDEX `idx_tenant_session_id` (`tenant_id`, `session_id`, `id`) USING BTREE;

-- 2) 按用户查自己的消息（管理端列表、导出）
ALTER TABLE `chat_message`
    ADD INDEX `idx_tenant_user_id` (`tenant_id`, `user_id`, `id`) USING BTREE;

-- 3) 会话列表：某个用户的会话，按 id 顺序
ALTER TABLE `chat_session`
    ADD INDEX `idx_tenant_user_id` (`tenant_id`, `user_id`, `id`) USING BTREE;

-- 4) 组卷：subject 等值 + exam_year 范围 + question_no 排序
--    现有唯一键是 (exam_year, subject, question_no)：exam_year 在最左，
--    而组卷条件是 exam_year BETWEEN（范围），范围列之后的 subject 用不上索引，
--    等价于"扫近十年全表再过滤科目"。把 subject 提到最左即可命中。
--    原唯一键保留不动（它负责"同一卷同一题号只能有一条"的业务约束）。
ALTER TABLE `exam_question`
    ADD INDEX `idx_subject_year` (`subject`, `exam_year`, `question_no`) USING BTREE;

-- 5) 让优化器立刻用上新统计信息（可选）
ANALYZE TABLE `chat_message`, `chat_session`, `exam_question`;

-- ----------------------------------------------------------------------------
-- 验收：执行完用 EXPLAIN 看三件事
--   1) type 是否为 ref / range（不是 ALL）
--   2) key 是否命中新索引
--   3) Extra 里是否还有 "Using filesort"（理想情况下没有）
--
-- EXPLAIN SELECT id, content, role FROM chat_message
--   WHERE tenant_id = 0 AND session_id = 2076944338398593026 ORDER BY id;
--
-- EXPLAIN SELECT id, session_title FROM chat_session
--   WHERE tenant_id = 0 AND user_id = 1 ORDER BY id;
--
-- EXPLAIN SELECT exam_year, subject, question_no, stem, answer FROM exam_question
--   WHERE exam_year BETWEEN 2017 AND 2026 AND subject = '数学'
--     AND stem IS NOT NULL AND answer <> '' ORDER BY RAND() LIMIT 200;
--   （ORDER BY RAND() 必然带 Using filesort，这是"随机取题"的固有代价，
--     我们靠 LIMIT 200~800 把排序规模限死，而不是靠索引解决。）
-- ----------------------------------------------------------------------------

-- 回滚：
-- ALTER TABLE `chat_message` DROP INDEX `idx_tenant_session_id`;
-- ALTER TABLE `chat_message` DROP INDEX `idx_tenant_user_id`;
-- ALTER TABLE `chat_session` DROP INDEX `idx_tenant_user_id`;
-- ALTER TABLE `exam_question` DROP INDEX `idx_subject_year`;

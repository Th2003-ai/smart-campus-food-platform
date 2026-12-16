-- =====================================================================
--  定时任务与 AI 接口加固 · 增量升级脚本
--
--  适用：已有 campus_ai_delivery 库（老库升级）；新库直接跑 schema.sql 即可，
--        本脚本也可以在空库上重复执行（建表用 IF NOT EXISTS，加列/加索引有存在性判断）。
--
--  执行方式：
--     mysql -u root -p campus_ai_delivery < upgrade-2026-12-05-task-and-ai-observe.sql
--     或在 Navicat / IDEA 控制台整段运行（需一次性执行，不能只选一半，
--     因为加列用了 PREPARE 动态语句）。
--
--  内容：
--    1) task_run_log     定时任务执行记录（任务中心的数据源）
--    2) ai_call_log      AI 调用观测（Token / 耗时 / 错误码）
--    3) review           增加 AI 分析状态列，并把历史数据标记为已完成/跳过
--    4) orders           增加 (order_status, create_time) 索引，给兜底对账用
--    5) sys_config       新增「评价自动分析」开关
--    6) sys_menu         新增「任务中心」「AI 配置」两个管理端菜单
-- =====================================================================

SET NAMES utf8mb4;

-- ---------------------------------------------------------------------
-- 1) 定时任务执行记录
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS task_run_log (
    id           VARCHAR(32)  NOT NULL COMMENT '记录ID',
    task_name    VARCHAR(64)  NOT NULL COMMENT '任务名（与 TaskRegistry 注册名一致）',
    task_title   VARCHAR(100)          DEFAULT NULL COMMENT '任务中文名',
    trigger_type VARCHAR(16)  NOT NULL DEFAULT 'CRON' COMMENT '触发方式：CRON 定时 / MANUAL 手动',
    status       VARCHAR(16)  NOT NULL COMMENT '结果：SUCCESS / FAILED',
    scanned      INT          NOT NULL DEFAULT 0 COMMENT '扫描/检查的记录数',
    affected     INT          NOT NULL DEFAULT 0 COMMENT '实际处理数（取消、清理、写入）',
    duration_ms  BIGINT       NOT NULL DEFAULT 0 COMMENT '耗时（毫秒）',
    message      VARCHAR(500)          DEFAULT NULL COMMENT '执行摘要',
    error        VARCHAR(1000)         DEFAULT NULL COMMENT '失败原因（截断）',
    node         VARCHAR(64)           DEFAULT NULL COMMENT '执行节点（主机名）',
    create_time  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '执行时间',
    PRIMARY KEY (id),
    KEY idx_task_name_time (task_name, create_time),
    KEY idx_create_time (create_time)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='定时任务执行记录';

-- ---------------------------------------------------------------------
-- 2) AI 调用观测
--    prompt_tokens / completion_tokens 允许为 NULL：流式响应不保证返回 usage，
--    这里不估算、不编造，查不到就留空。
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS ai_call_log (
    id                VARCHAR(32)  NOT NULL COMMENT '记录ID',
    capability        VARCHAR(64)  NOT NULL COMMENT '能力：nl-order / semantic-search / chatbot / review-analysis ...',
    provider          VARCHAR(50)           DEFAULT NULL COMMENT '服务商标识',
    model             VARCHAR(100)          DEFAULT NULL COMMENT '模型名',
    prompt_tokens     INT                   DEFAULT NULL COMMENT '输入 Token',
    completion_tokens INT                   DEFAULT NULL COMMENT '输出 Token',
    total_tokens      INT                   DEFAULT NULL COMMENT '合计 Token',
    latency_ms        BIGINT       NOT NULL DEFAULT 0 COMMENT '耗时（毫秒）',
    success           TINYINT      NOT NULL DEFAULT 1 COMMENT '是否成功：1是 0否',
    error_code        INT                   DEFAULT NULL COMMENT '业务错误码（60011 Key失效 / 60012 限流 / 60014 超时 ...）',
    error_msg         VARCHAR(500)          DEFAULT NULL COMMENT '错误摘要',
    create_time       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '调用时间',
    PRIMARY KEY (id),
    KEY idx_capability_time (capability, create_time),
    KEY idx_create_time (create_time)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='AI 调用观测日志';

-- ---------------------------------------------------------------------
-- 3) review 增加 AI 分析状态列
--    ai_status：0 待分析 / 1 成功 / 2 失败待重试 / 3 跳过（无内容或未启用）
-- ---------------------------------------------------------------------
SET @col := (SELECT COUNT(*) FROM information_schema.COLUMNS
             WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'review' AND COLUMN_NAME = 'ai_status');
SET @sql := IF(@col = 0,
    'ALTER TABLE review ADD COLUMN ai_status TINYINT NOT NULL DEFAULT 0 COMMENT ''AI分析状态：0待分析 1成功 2失败待重试 3跳过'' AFTER ai_analyze_time',
    'SELECT ''review.ai_status 已存在''');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @col := (SELECT COUNT(*) FROM information_schema.COLUMNS
             WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'review' AND COLUMN_NAME = 'ai_error');
SET @sql := IF(@col = 0,
    'ALTER TABLE review ADD COLUMN ai_error VARCHAR(255) DEFAULT NULL COMMENT ''AI分析失败原因'' AFTER ai_status',
    'SELECT ''review.ai_error 已存在''');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @col := (SELECT COUNT(*) FROM information_schema.COLUMNS
             WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'review' AND COLUMN_NAME = 'ai_retry_count');
SET @sql := IF(@col = 0,
    'ALTER TABLE review ADD COLUMN ai_retry_count TINYINT NOT NULL DEFAULT 0 COMMENT ''AI分析已重试次数'' AFTER ai_error',
    'SELECT ''review.ai_retry_count 已存在''');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 历史数据标记（幂等）：
--   已经分析出标签的评价 → 成功
--   一小时前仍未分析出标签的评价 → 跳过（避免升级后一次性把历史评价全丢给大模型烧 Token；
--   需要补分析时，商户在「评价管理」里逐条点「重新分析」即可）
UPDATE review SET ai_status = 1
 WHERE ai_status = 0 AND ai_tags IS NOT NULL AND ai_tags <> '';

UPDATE review SET ai_status = 3
 WHERE ai_status = 0 AND (ai_tags IS NULL OR ai_tags = '')
   AND create_time < DATE_SUB(NOW(), INTERVAL 1 HOUR);

-- ---------------------------------------------------------------------
-- 4) orders 增加状态+时间联合索引（兜底对账与超时扫描都会用到）
--    注意：orders 没有 deleted 字段，取消语义由 order_status = 5 表达
-- ---------------------------------------------------------------------
SET @idx := (SELECT COUNT(*) FROM information_schema.STATISTICS
             WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'orders' AND INDEX_NAME = 'idx_order_status_time');
SET @sql := IF(@idx = 0,
    'ALTER TABLE orders ADD INDEX idx_order_status_time (order_status, create_time)',
    'SELECT ''orders.idx_order_status_time 已存在''');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ---------------------------------------------------------------------
-- 5) 系统配置：评价自动分析开关（1 开 / 0 关）
--    config_key 上有唯一索引，用 ON DUPLICATE KEY 保证脚本可重复执行
-- ---------------------------------------------------------------------
INSERT INTO sys_config (id, config_key, config_value, remark)
VALUES ('CF00000000000000000000000000A1', 'ai.review.auto-analyze', '1',
        '评价提交后是否自动做 AI 标签/情感分析：1开 0关（关掉后商户仍可手动分析）')
ON DUPLICATE KEY UPDATE remark = VALUES(remark);

-- ---------------------------------------------------------------------
-- 6) 管理端菜单：任务中心、AI 配置（挂在「系统管理」405 下）
--    先删后插，保证可重复执行。
--    注意：前端左侧导航是 AppShell.vue 里写死的数组，这两条主要用于「菜单权限树」展示。
-- ---------------------------------------------------------------------
DELETE FROM sys_menu WHERE id IN ('4053', '4054');

INSERT INTO sys_menu (id, parent_id, menu_name, menu_type, path, component, perms, icon, sort, visible, status)
VALUES ('4053', '405', '任务中心', 1, '/admin/tasks',     'views/admin/TaskCenter', NULL, 'Timer',      30, 1, 1),
       ('4054', '405', 'AI 配置', 1, '/admin/ai-config', 'views/admin/AiConfig',   NULL, 'MagicStick', 40, 1, 1);

-- ---------------------------------------------------------------------
-- 验证
-- ---------------------------------------------------------------------
SELECT 'task_run_log' AS table_name, COUNT(*) AS rows_now FROM task_run_log
UNION ALL SELECT 'ai_call_log', COUNT(*) FROM ai_call_log
UNION ALL SELECT 'review 未分析(待重试)', COUNT(*) FROM review WHERE ai_status = 2
UNION ALL SELECT 'review 跳过分析', COUNT(*) FROM review WHERE ai_status = 3;
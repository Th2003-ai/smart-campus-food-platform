-- 补齐任务中心与 AI 调用日志表（只建表，不改菜单）
USE campus_ai_delivery;

CREATE TABLE IF NOT EXISTS task_run_log (
    id           VARCHAR(32)  NOT NULL,
    task_name    VARCHAR(64)  NOT NULL,
    task_title   VARCHAR(100)          DEFAULT NULL,
    trigger_type VARCHAR(16)  NOT NULL DEFAULT 'CRON',
    status       VARCHAR(16)  NOT NULL,
    scanned      INT          NOT NULL DEFAULT 0,
    affected     INT          NOT NULL DEFAULT 0,
    duration_ms  BIGINT       NOT NULL DEFAULT 0,
    message      VARCHAR(500)          DEFAULT NULL,
    error        VARCHAR(1000)         DEFAULT NULL,
    node         VARCHAR(64)           DEFAULT NULL,
    create_time  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_task_name_time (task_name, create_time),
    KEY idx_create_time (create_time)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='定时任务执行记录';

CREATE TABLE IF NOT EXISTS ai_call_log (
    id                VARCHAR(32)  NOT NULL,
    capability        VARCHAR(64)  NOT NULL,
    provider          VARCHAR(50)           DEFAULT NULL,
    model             VARCHAR(100)          DEFAULT NULL,
    prompt_tokens     INT                   DEFAULT NULL,
    completion_tokens INT                   DEFAULT NULL,
    total_tokens      INT                   DEFAULT NULL,
    latency_ms        BIGINT       NOT NULL DEFAULT 0,
    success           TINYINT      NOT NULL DEFAULT 1,
    error_code        INT                   DEFAULT NULL,
    error_msg         VARCHAR(500)          DEFAULT NULL,
    create_time       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_capability_time (capability, create_time),
    KEY idx_create_time (create_time)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT ='AI 调用观测日志';

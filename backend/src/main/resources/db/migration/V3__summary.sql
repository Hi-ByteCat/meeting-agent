-- 第 4 步：会议纪要

-- 纪要正文（概述、议题、结论）结构比较灵活，整体存成 JSON；一场会议只有一份
CREATE TABLE meeting_summary
(
    id                BIGINT       NOT NULL AUTO_INCREMENT,
    meeting_id        BIGINT       NOT NULL,
    content           JSON         NOT NULL COMMENT '纪要正文：overview + topics',
    model             VARCHAR(100) NULL COMMENT '生成用的大模型',
    chunk_count       INT          NOT NULL COMMENT '分几段生成（1 表示一次生成，>1 表示 Map-Reduce）',
    prompt_tokens     INT          NOT NULL DEFAULT 0 COMMENT '输入 token 数（成本统计）',
    completion_tokens INT          NOT NULL DEFAULT 0 COMMENT '输出 token 数',
    elapsed_ms        INT          NOT NULL COMMENT '生成耗时',
    invalid_refs      INT          NOT NULL DEFAULT 0 COMMENT '被过滤掉的无效引用数（大模型编造的句子编号）',
    created_at        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_meeting (meeting_id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci COMMENT ='会议纪要';

-- 待办单独建表而不是放进 JSON：后面 Agent 要按人查待办、改状态、发提醒，需要能按列查询和更新
CREATE TABLE todo_item
(
    id         BIGINT       NOT NULL AUTO_INCREMENT,
    meeting_id BIGINT       NOT NULL,
    task       VARCHAR(500) NOT NULL COMMENT '要做的事',
    owner      VARCHAR(100) NULL COMMENT '负责人（名字或"说话人N"）',
    due_text   VARCHAR(100) NULL COMMENT '截止时间（会上的原话，如"下周五"）',
    refs       VARCHAR(200) NULL COMMENT '依据的句子编号，逗号分隔',
    status     VARCHAR(20)  NOT NULL DEFAULT 'OPEN' COMMENT 'OPEN / DONE',
    created_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_meeting (meeting_id),
    KEY idx_owner_status (owner, status)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci COMMENT ='会议待办';

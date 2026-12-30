-- Agent 多会话列表元数据 + 写操作结构化审批记录（Human-in-the-loop）
CREATE TABLE agent_conversation
(
    id           VARCHAR(64)  NOT NULL COMMENT '对话 ID（与 Redis 记忆 key 对应）',
    title        VARCHAR(120) NOT NULL COMMENT '对话标题（首条消息摘要或自定义）',
    last_message VARCHAR(300) NULL COMMENT '最后一条消息摘要',
    created_at   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_updated (updated_at)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci COMMENT ='Agent 会话列表';

CREATE TABLE agent_pending_action
(
    id              BIGINT       NOT NULL AUTO_INCREMENT,
    conversation_id VARCHAR(64)  NOT NULL COMMENT '所属对话 ID',
    tool_name       VARCHAR(64)  NOT NULL COMMENT '工具名：create_todo / update_todo_status / create_reminder',
    arguments_json  TEXT         NOT NULL COMMENT '模型请求的工具参数 JSON',
    summary         VARCHAR(500) NOT NULL COMMENT '人类可读的变更预览',
    status          VARCHAR(20)  NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING / APPROVED / REJECTED / FAILED',
    result_text     TEXT         NULL COMMENT '审批执行后的返回或错误信息',
    created_at      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    resolved_at     DATETIME     NULL,
    PRIMARY KEY (id),
    KEY idx_conv_status (conversation_id, status)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci COMMENT ='Agent 待审批写操作';

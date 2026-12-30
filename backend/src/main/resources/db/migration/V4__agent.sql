-- 第 6 步：Agent（手动新建待办、提醒）

-- 待办来源：纪要自动提取的（SUMMARY）在重新生成纪要时会整体替换；
-- Agent 或用户新建的（AGENT）不能被一起删掉，所以要区分。手动新建的待办可以不关联会议
ALTER TABLE todo_item
    MODIFY meeting_id BIGINT NULL,
    ADD COLUMN source VARCHAR(20) NOT NULL DEFAULT 'SUMMARY' COMMENT 'SUMMARY：纪要提取 / AGENT：Agent 或用户新建' AFTER status;

-- 提醒：到时间后由定时任务推送
CREATE TABLE reminder
(
    id              BIGINT       NOT NULL AUTO_INCREMENT,
    content         VARCHAR(500) NOT NULL COMMENT '提醒内容',
    remind_at       DATETIME     NOT NULL COMMENT '提醒时间',
    todo_id         BIGINT       NULL COMMENT '关联的待办（可选）',
    conversation_id VARCHAR(64)  NULL COMMENT '在哪次 Agent 对话中创建的',
    status          VARCHAR(20)  NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING / SENT / CANCELLED',
    sent_at         DATETIME     NULL,
    created_at      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    -- 定时任务的查询条件是 status = 'PENDING' AND remind_at <= now，联合索引正好覆盖
    KEY idx_status_time (status, remind_at)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci COMMENT ='提醒';

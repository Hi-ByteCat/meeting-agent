-- 会议表：一条记录对应一次上传的会议音视频
-- 设计要点（面试常问）：
--   1. 主键用自增 BIGINT：B+ 树按顺序插入，不会页分裂；比 UUID 主键省空间、插入快
--   2. 逻辑删除 deleted：删除只是标记，误删可恢复，也方便审计
--   3. status 用字符串存枚举名：可读性好，以后加状态不用改表结构
--   4. 索引：列表页按创建时间倒序查未删除的会议，所以建 (deleted, created_at) 联合索引
CREATE TABLE IF NOT EXISTS meeting
(
    id                BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    title             VARCHAR(200) NOT NULL COMMENT '会议标题',
    original_filename VARCHAR(255) NOT NULL COMMENT '上传时的原始文件名',
    storage_path      VARCHAR(500) NOT NULL COMMENT '文件存储的相对路径',
    file_size         BIGINT       NOT NULL COMMENT '文件大小（字节）',
    media_kind        VARCHAR(10)  NOT NULL COMMENT '媒体类型：AUDIO / VIDEO',
    duration_sec      INT          NULL COMMENT '时长（秒），转写时填充',
    status            VARCHAR(20)  NOT NULL DEFAULT 'UPLOADED' COMMENT '处理状态',
    error_msg         VARCHAR(1000) NULL COMMENT '处理失败的原因',
    created_at        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updated_at        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    deleted           TINYINT      NOT NULL DEFAULT 0 COMMENT '逻辑删除：0 正常，1 已删除',
    PRIMARY KEY (id),
    KEY idx_deleted_created (deleted, created_at)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci COMMENT ='会议';

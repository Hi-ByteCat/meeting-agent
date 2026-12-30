-- 轻量级用户认证（默认关闭 AUTH_ENABLED=false，团队部署时开启）
CREATE TABLE app_user
(
    id            BIGINT       NOT NULL AUTO_INCREMENT,
    username      VARCHAR(64)  NOT NULL COMMENT '登录用户名（唯一）',
    password_hash VARCHAR(200) NOT NULL COMMENT 'PBKDF2-HMAC-SHA256 盐值哈希',
    display_name  VARCHAR(64)  NOT NULL COMMENT '显示名称',
    role          VARCHAR(20)  NOT NULL DEFAULT 'USER' COMMENT 'ADMIN / USER',
    created_at    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_username (username)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci COMMENT ='系统用户';

ALTER TABLE meeting
    ADD COLUMN owner_user_id BIGINT NULL COMMENT '上传用户 ID（开启鉴权后记录）' AFTER deleted,
    ADD KEY idx_owner_user (owner_user_id);

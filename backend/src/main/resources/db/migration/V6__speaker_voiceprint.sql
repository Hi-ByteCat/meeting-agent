-- 说话人命名与跨会议声纹库（基于 CAM++ 聚类中心向量）

-- 团队声纹档案：记录已登记人员的 CAM++ 平均声纹向量，用于后续会议自动认人
CREATE TABLE voiceprint_profile
(
    id                BIGINT      NOT NULL AUTO_INCREMENT,
    name              VARCHAR(64) NOT NULL COMMENT '说话人姓名（唯一）',
    embedding         JSON        NOT NULL COMMENT 'L2 归一化后的 192 维 CAM++ 声纹向量',
    sample_count      INT         NOT NULL DEFAULT 1 COMMENT '已融合的声纹样本次数（增量平均用）',
    source_meeting_id BIGINT      NULL COMMENT '最近一次登记/更新的来源会议',
    created_at        DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at        DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_name (name)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci COMMENT ='跨会议声纹库';

-- 单场会议的说话人映射与声纹中心：把说话人 0/1/2 映射为真名，并保留本场聚类中心向量
CREATE TABLE meeting_speaker
(
    id            BIGINT      NOT NULL AUTO_INCREMENT,
    meeting_id    BIGINT      NOT NULL COMMENT '所属会议',
    speaker_index INT         NOT NULL COMMENT '本场会议的说话人编号（0, 1, 2...）',
    display_name  VARCHAR(64) NULL COMMENT '展示名称（人工命名或声纹自动匹配）',
    voiceprint_id BIGINT      NULL COMMENT '关联的声纹库档案 ID',
    embedding     JSON        NULL COMMENT '本场该说话人的 CAM++ 聚类中心向量（L2 归一化）',
    match_score   DOUBLE      NULL COMMENT '声纹自动匹配的余弦相似度',
    auto_matched  TINYINT     NOT NULL DEFAULT 0 COMMENT '1=声纹自动匹配，0=人工命名或未命名',
    created_at    DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at    DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_meeting_speaker (meeting_id, speaker_index),
    KEY idx_voiceprint (voiceprint_id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci COMMENT ='会议说话人映射';

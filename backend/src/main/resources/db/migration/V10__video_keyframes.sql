-- 视频会议关键帧 / PPT 翻页抽取与视觉理解（VLM）
CREATE TABLE meeting_keyframe
(
    id           BIGINT       NOT NULL AUTO_INCREMENT,
    meeting_id   BIGINT       NOT NULL COMMENT '所属会议',
    seq          INT          NOT NULL COMMENT '关键帧序号，从 0 开始',
    timestamp_ms INT          NOT NULL COMMENT '帧所在时间（毫秒）',
    image_path   VARCHAR(500) NOT NULL COMMENT '相对 app.storage.root 的图片路径',
    caption      TEXT         NULL COMMENT 'VLM 提取的屏幕/PPT 要点、图表数据或人工备注',
    created_at   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_meeting_seq (meeting_id, seq),
    KEY idx_meeting_ts (meeting_id, timestamp_ms)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci COMMENT ='视频会议关键帧';

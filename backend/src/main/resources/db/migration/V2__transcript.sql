-- 第 3 步：语音识别
-- Flyway 按文件名里的版本号（V1、V2…）顺序执行，执行过的记在 flyway_schema_history 表里，不会重复执行。
-- 规则：已经执行过的脚本不能再改（Flyway 会校验文件校验和），要改表就新建一个更高版本的脚本。

ALTER TABLE meeting
    ADD COLUMN hotwords       VARCHAR(500) NULL COMMENT '热词，空格分隔（人名、项目名等，提高识别准确率）' AFTER media_kind,
    ADD COLUMN asr_elapsed_ms INT          NULL COMMENT '语音识别耗时（毫秒），用于统计实时率 RTF' AFTER duration_sec;

-- 转写结果按句子存：后面生成纪要、RAG 检索、回答时标注"第几分钟谁说的"都要用到时间戳和说话人
CREATE TABLE transcript_segment
(
    id         BIGINT   NOT NULL AUTO_INCREMENT,
    meeting_id BIGINT   NOT NULL COMMENT '所属会议',
    seq        INT      NOT NULL COMMENT '句子序号，从 0 开始',
    start_ms   INT      NOT NULL COMMENT '开始时间（毫秒）',
    end_ms     INT      NOT NULL COMMENT '结束时间（毫秒）',
    speaker    INT      NULL COMMENT '说话人编号，从 0 开始；未识别时为空',
    text       TEXT     NOT NULL COMMENT '句子内容',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    -- 唯一索引：同一会议的句子序号不能重复；同时也覆盖了"按会议查全部句子并排序"这个查询
    UNIQUE KEY uk_meeting_seq (meeting_id, seq)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci COMMENT ='会议转写结果（按句）';

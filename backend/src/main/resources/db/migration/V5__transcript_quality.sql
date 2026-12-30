-- 第 7 步：转写质量提升
-- 1. 参会人数：说话人聚类默认自己估计人数，多人远场录音里常把几个人并成一个。
--    AliMeeting 8 场会议实测：告诉模型人数后 cpCER 从 47.6% 降到 39.2%
-- 2. 大模型校对：校对后的文字写回 text（后面的纪要、检索都用它），识别原文存进 raw_text，可以对照、回退
ALTER TABLE meeting
    ADD COLUMN speaker_num TINYINT       NULL COMMENT '参会人数（可选，用户填写），用于说话人聚类' AFTER hotwords,
    ADD COLUMN terms       VARCHAR(1000) NULL COMMENT '大模型从转写稿中提取的术语，空格分隔' AFTER speaker_num;

ALTER TABLE transcript_segment
    ADD COLUMN raw_text TEXT NULL COMMENT '大模型校对前的识别原文；没被修改过为空' AFTER text;

-- 会议元数据：实际开会日期、所属项目、标签（支持列表、RAG 与 Agent 结构化过滤）
ALTER TABLE meeting
    ADD COLUMN meeting_date DATE         NULL COMMENT '实际开会日期（为空则默认按上传日期）' AFTER title,
    ADD COLUMN project      VARCHAR(64)  NULL COMMENT '所属项目/专题（如：星火项目）' AFTER meeting_date,
    ADD COLUMN tags         VARCHAR(255) NULL COMMENT '标签，逗号分隔（如：周会,技术评审）' AFTER project,
    ADD KEY idx_deleted_date (deleted, meeting_date),
    ADD KEY idx_deleted_project (deleted, project);

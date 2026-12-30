-- 外部提醒推送渠道（飞书 / 钉钉 / 企业微信 / 自定义 Webhook）
CREATE TABLE webhook_channel
(
    id         BIGINT       NOT NULL AUTO_INCREMENT,
    name       VARCHAR(64)  NOT NULL COMMENT '渠道名称（如：产品组飞书群）',
    provider   VARCHAR(20)  NOT NULL COMMENT 'FEISHU / DINGTALK / WECOM / CUSTOM',
    url        VARCHAR(500) NOT NULL COMMENT 'Webhook URL',
    secret     VARCHAR(200) NULL COMMENT '签名密钥（飞书/钉钉加签机器人可选）',
    enabled    TINYINT      NOT NULL DEFAULT 1 COMMENT '1 启用，0 停用',
    created_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci COMMENT ='外部提醒 Webhook 渠道';

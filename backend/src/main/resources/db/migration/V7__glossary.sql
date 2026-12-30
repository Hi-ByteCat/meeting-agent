-- 团队术语库（全局热词 + 校对参考表）
CREATE TABLE glossary_term
(
    id         BIGINT       NOT NULL AUTO_INCREMENT,
    term       VARCHAR(64)  NOT NULL COMMENT '标准术语写法（如项目名、人名、专有名词）',
    category   VARCHAR(32)  NULL COMMENT '分类：人名 / 产品 / 术语 / 机构 等',
    aliases    VARCHAR(255) NULL COMMENT '常见误写，空格或逗号分隔（供大模型校对参考）',
    created_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_term (term)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci COMMENT ='团队术语库';

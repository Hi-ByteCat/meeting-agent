-- 自定义纪要模板（常规例会 / 技术评审 / 需求访谈 / 1v1 沟通 + 用户自定义）
CREATE TABLE summary_template
(
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    code        VARCHAR(64)  NOT NULL COMMENT '模板唯一编码',
    name        VARCHAR(64)  NOT NULL COMMENT '模板名称',
    description VARCHAR(200) NULL COMMENT '适用场景简介',
    instruction TEXT         NOT NULL COMMENT '附加给纪要大模型的专项要求',
    builtin     TINYINT      NOT NULL DEFAULT 0 COMMENT '1 内置模板（不可删除），0 自定义',
    created_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_code (code)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci COMMENT ='会议纪要模板';

INSERT INTO summary_template (code, name, description, instruction, builtin)
VALUES ('default', '常规例会', '通用周会、同步会与综合讨论，均衡总结概述、议题、结论与待办',
        '按常规会议纪要整理：概述交代会议背景与结果，议题清晰归纳各方观点与结论，待办聚焦明确承诺的事项。', 1),
       ('tech_review', '技术评审', '架构评审、方案选型与代码/接口设计讨论',
        '这是技术评审会议。请重点提炼：1）各备选方案的核心差异与优缺点；2）最终技术选型及理由；3）讨论中暴露的性能、稳定性、兼容性或安全风险；4）评审通过条件、遗留问题与技术改造待办。', 1),
       ('customer_interview', '需求 / 客户访谈', '用户调研、客户沟通与需求挖掘会议',
        '这是需求或客户访谈。请重点提炼：1）客户/用户的核心痛点与使用场景；2）明确提出的功能诉求及优先级信号；3）提到的竞品对比或顾虑/异议；4）需产品、研发或销售跟进的验证与答复事项。', 1),
       ('one_on_one', '1v1 沟通 / 复盘', '团队成员一对一沟通、项目复盘与绩效对齐',
        '这是 1v1 沟通或项目复盘。请重点提炼：1）近期关键成果与亮点；2）遇到的障碍、资源缺口或可改进点；3）双方达成的目标与预期对齐；4）各自承诺的支持动作与后续跟进节点。', 1);

ALTER TABLE meeting_summary
    ADD COLUMN template_code VARCHAR(64) NULL COMMENT '生成时使用的纪要模板编码' AFTER model;

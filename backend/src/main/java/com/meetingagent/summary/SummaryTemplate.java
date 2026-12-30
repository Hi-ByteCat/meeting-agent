package com.meetingagent.summary;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("summary_template")
public class SummaryTemplate {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String code;
    private String name;
    private String description;
    private String instruction;
    private Boolean builtin;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}

package com.meetingagent.glossary;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("glossary_term")
public class GlossaryTerm {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String term;
    private String category;
    private String aliases;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}

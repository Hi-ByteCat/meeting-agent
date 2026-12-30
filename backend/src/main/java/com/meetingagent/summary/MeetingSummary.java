package com.meetingagent.summary;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("meeting_summary")
public class MeetingSummary {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long meetingId;
    /** JSON 字符串：{"overview": ..., "topics": [...]}（待办单独存在 todo_item 表） */
    private String content;
    private String model;
    private String templateCode;
    private Integer chunkCount;
    private Integer promptTokens;
    private Integer completionTokens;
    private Integer elapsedMs;
    private Integer invalidRefs;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}

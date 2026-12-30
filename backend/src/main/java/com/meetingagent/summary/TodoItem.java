package com.meetingagent.summary;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("todo_item")
public class TodoItem {

    public static final String OPEN = "OPEN";
    public static final String DONE = "DONE";
    public static final String SOURCE_SUMMARY = "SUMMARY";
    public static final String SOURCE_AGENT = "AGENT";

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long meetingId;
    private String task;
    private String owner;
    private String dueText;
    /** 逗号分隔的句子编号，如 "12,15" */
    private String refs;
    /** OPEN / DONE */
    private String status;
    /** SUMMARY：纪要提取 / AGENT：Agent 或用户新建 */
    private String source;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}

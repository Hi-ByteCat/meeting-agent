package com.meetingagent.agent;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("agent_pending_action")
public class AgentPendingAction {

    public static final String PENDING = "PENDING";
    public static final String APPROVED = "APPROVED";
    public static final String REJECTED = "REJECTED";
    public static final String FAILED = "FAILED";

    @TableId(type = IdType.AUTO)
    private Long id;

    private String conversationId;
    private String toolName;
    private String argumentsJson;
    private String summary;
    private String status;
    private String resultText;
    private LocalDateTime createdAt;
    private LocalDateTime resolvedAt;
}

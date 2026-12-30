package com.meetingagent.reminder;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("webhook_channel")
public class WebhookChannel {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String name;
    /** FEISHU / DINGTALK / WECOM / CUSTOM */
    private String provider;
    private String url;
    private String secret;
    private Boolean enabled;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}

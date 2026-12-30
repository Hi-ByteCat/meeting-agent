package com.meetingagent.vision;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("meeting_keyframe")
public class MeetingKeyframe {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long meetingId;
    private Integer seq;
    private Integer timestampMs;
    private String imagePath;
    private String caption;
    private LocalDateTime createdAt;
}

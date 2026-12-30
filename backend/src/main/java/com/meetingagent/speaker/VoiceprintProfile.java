package com.meetingagent.speaker;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 跨会议声纹档案（基于 CAM++ 192 维归一化向量） */
@Data
@TableName("voiceprint_profile")
public class VoiceprintProfile {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String name;
    /** L2 归一化后的声纹向量，JSON 数组字符串 */
    private String embedding;
    private Integer sampleCount;
    private Long sourceMeetingId;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}

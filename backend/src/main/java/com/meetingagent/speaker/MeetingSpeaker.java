package com.meetingagent.speaker;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 单场会议的说话人映射（speaker_index -> 真实姓名）及本场 CAM++ 聚类中心向量 */
@Data
@TableName("meeting_speaker")
public class MeetingSpeaker {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long meetingId;
    private Integer speakerIndex;
    private String displayName;
    private Long voiceprintId;
    /** 本场该说话人的 CAM++ 聚类中心向量（JSON 数组字符串） */
    private String embedding;
    private Double matchScore;
    private Boolean autoMatched;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}

package com.meetingagent.transcript;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 转写结果中的一句话，对应 transcript_segment 表 */
@Data
@TableName("transcript_segment")
public class TranscriptSegment {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long meetingId;
    private Integer seq;
    private Integer startMs;
    private Integer endMs;
    private Integer speaker;
    private String text;
    /** 大模型校对前的识别原文；没被修改过的句子为空 */
    private String rawText;
    private LocalDateTime createdAt;
}

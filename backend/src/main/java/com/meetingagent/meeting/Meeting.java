package com.meetingagent.meeting;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import com.meetingagent.storage.MediaKind;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 会议实体，对应 meeting 表。
 * MyBatis-Plus 默认把驼峰字段映射成下划线列名：originalFilename → original_filename。
 * 枚举字段默认按名字存储（"AUDIO"、"UPLOADED"），和表里的 VARCHAR 对应。
 */
@Data
@TableName("meeting")
public class Meeting {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String title;
    /** 实际开会日期（可选，补录历史会议时与上传时间区分） */
    private LocalDate meetingDate;
    /** 所属项目 / 专题 */
    private String project;
    /** 标签（逗号分隔，如 "周会,技术评审"） */
    private String tags;
    private String originalFilename;
    private String storagePath;
    private Long fileSize;
    private MediaKind mediaKind;
    private String hotwords;
    /** 参会人数（可选，上传时由用户填写）：告诉说话人聚类按几个人来分 */
    private Integer speakerNum;
    /** 大模型从转写稿里提取的术语（空格分隔）：校对时作参考，也展示给用户 */
    private String terms;
    private Integer durationSec;
    private Integer asrElapsedMs;
    private MeetingStatus status;
    private String errorMsg;

    /** 这两个时间由数据库默认值维护，Java 这边插入时不传 */
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    @TableLogic
    private Integer deleted;

    /** 上传人用户 ID（开启 AUTH_ENABLED=true 时记录） */
    private Long ownerUserId;
}

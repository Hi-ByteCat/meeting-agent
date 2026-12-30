package com.meetingagent.meeting;

/**
 * 会议处理状态（状态机）：
 *   UPLOADED → QUEUED（排队）→ TRANSCRIBING（转写中）→ TRANSCRIBED → SUMMARIZING → DONE
 *   任何一步出错 → FAILED，可以重新提交
 */
public enum MeetingStatus {
    UPLOADED,
    QUEUED,
    TRANSCRIBING,
    TRANSCRIBED,
    SUMMARIZING,
    DONE,
    FAILED
}

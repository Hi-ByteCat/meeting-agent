package com.meetingagent.common;

/**
 * 会议处理进度事件（Spring 应用内事件）。
 *
 * 转写、纪要等模块只管发布事件，不关心谁在听：
 *   - ProgressHub 听到后通过 SSE 推给前端
 *   - SummaryService 听到 TRANSCRIBED 后自动开始生成纪要
 * 这样转写模块不需要依赖纪要模块（解耦），以后加新的后续步骤（比如建 RAG 索引）也只要多一个监听器。
 *
 * @param terminal 是否是最终状态（DONE / FAILED），前端收到后可以关闭连接
 */
public record MeetingProgressEvent(Long meetingId, String stage, String message, boolean terminal) {

    public static MeetingProgressEvent of(Long meetingId, String stage, String message) {
        return new MeetingProgressEvent(meetingId, stage, message, false);
    }

    public static MeetingProgressEvent end(Long meetingId, String stage, String message) {
        return new MeetingProgressEvent(meetingId, stage, message, true);
    }
}

package com.meetingagent.rag;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * ES 索引 meeting_chunks 里的一条文档（一个检索单元）。
 *
 * 三种来源（kind）：
 *   TRANSCRIPT：转写原文的一个窗口（连续几句），回答细节问题靠它
 *   TOPIC：纪要里的一个议题（要点 + 结论），回答"讨论了什么、结论是什么"这类概括性问题更准
 *   TODO：一条待办
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record RagDocument(
        @JsonProperty("meeting_id") Long meetingId,
        @JsonProperty("meeting_title") String meetingTitle,
        String kind,
        @JsonProperty("seq_from") Integer seqFrom,
        @JsonProperty("seq_to") Integer seqTo,
        @JsonProperty("start_ms") Integer startMs,
        List<Integer> speakers,
        /** 依据的句子编号：TRANSCRIPT 是窗口内全部句子，TOPIC/TODO 是纪要里的 refs */
        List<Integer> refs,
        String text,
        /** 向量只在写入时带上，检索时不取回（1024 个浮点数，没必要传） */
        List<Float> vector) {

    public static final String TRANSCRIPT = "TRANSCRIPT";
    public static final String TOPIC = "TOPIC";
    public static final String TODO = "TODO";
    public static final String KEYFRAME = "KEYFRAME";

    /** 送去向量化 / 重排序的文本：前面加上会议标题，让片段"知道"自己出自哪场会议（上下文增强） */
    public String contextualText() {
        return "会议：" + meetingTitle + "\n" + text;
    }

    public RagDocument withVector(List<Float> v) {
        return new RagDocument(meetingId, meetingTitle, kind, seqFrom, seqTo, startMs, speakers, refs, text, v);
    }
}

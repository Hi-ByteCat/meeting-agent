package com.meetingagent.transcript;

import java.util.Map;

/** 返回给前端的一句转写结果。rawText：被大模型校对过的句子的识别原文，没改过为 null */
public record SegmentVO(int seq, int startMs, int endMs, Integer speaker, String speakerName,
                        String text, String rawText) {

    public static SegmentVO from(TranscriptSegment s) {
        return from(s, Map.of());
    }

    public static SegmentVO from(TranscriptSegment s, Map<Integer, String> speakerNames) {
        String name = s.getSpeaker() == null || speakerNames == null ? null : speakerNames.get(s.getSpeaker());
        return new SegmentVO(s.getSeq(), s.getStartMs(), s.getEndMs(), s.getSpeaker(), name, s.getText(), s.getRawText());
    }
}

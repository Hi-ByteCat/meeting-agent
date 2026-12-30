package com.meetingagent.transcript;

import java.util.Map;

/** 大模型校对的一处修改：before 是识别原文，after 是校对后的文字 */
public record CorrectionVO(int seq, int startMs, Integer speaker, String speakerName, String before, String after) {

    public static CorrectionVO from(TranscriptSegment s) {
        return from(s, Map.of());
    }

    public static CorrectionVO from(TranscriptSegment s, Map<Integer, String> speakerNames) {
        String name = s.getSpeaker() == null || speakerNames == null ? null : speakerNames.get(s.getSpeaker());
        return new CorrectionVO(s.getSeq(), s.getStartMs(), s.getSpeaker(), name, s.getRawText(), s.getText());
    }
}

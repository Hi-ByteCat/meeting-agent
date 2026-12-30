package com.meetingagent.vision;

import com.meetingagent.rag.RagChunker;
import com.meetingagent.rag.RagDocument;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class KeyframeExtractorTest {

    @Test
    void parsesPtsMillisFromFfmpegShowinfo() {
        String stderr = """
                [Parsed_showinfo_2 @ 0x1] n:   0 pts: 0 pts_time:0.000   fmt:yuv420p
                [Parsed_showinfo_2 @ 0x1] n:   1 pts: 120 pts_time:12.345 fmt:yuv420p
                [Parsed_showinfo_2 @ 0x1] n:   2 pts: 900 pts_time:95.5    fmt:yuv420p
                """;
        assertThat(KeyframeExtractor.parsePtsMillis(stderr)).containsExactly(0, 12345, 95500);
    }

    @Test
    void deduplicatesCloseFramesAndCapsMaxCount() {
        List<Integer> ts = List.of(0, 1000, 3000, 6000, 12000, 20000, 30000, 40000);
        // 最小间隔 5000ms：0, 6000, 12000, 20000, 30000, 40000 -> 共 6 帧，上限 4 帧时均匀保留首尾
        List<Integer> selected = KeyframeExtractor.selectIndices(ts, ts.size(), 5000, 4);
        assertThat(selected).hasSize(4);
        assertThat(selected.get(0)).isEqualTo(0);
        assertThat(selected.get(selected.size() - 1)).isEqualTo(7);
    }

    @Test
    void keyframeChunksOnlyIndexCaptionedFrames() {
        MeetingKeyframe k1 = new MeetingKeyframe();
        k1.setSeq(0);
        k1.setTimestampMs(65_000);
        k1.setCaption("Q4 营收目标：1.2 亿元，同比增长 35%");

        MeetingKeyframe k2 = new MeetingKeyframe();
        k2.setSeq(1);
        k2.setTimestampMs(120_000);
        k2.setCaption(null);

        List<RagDocument> docs = RagChunker.keyframeChunks("季度复盘", 3L, List.of(k1, k2));
        assertThat(docs).hasSize(1);
        assertThat(docs.get(0).kind()).isEqualTo(RagDocument.KEYFRAME);
        assertThat(docs.get(0).text()).contains("01:05", "1.2 亿元");
    }
}

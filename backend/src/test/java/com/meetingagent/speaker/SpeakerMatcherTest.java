package com.meetingagent.speaker;

import com.meetingagent.rag.RagChunker;
import com.meetingagent.summary.TranscriptChunker;
import com.meetingagent.transcript.TranscriptSegment;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class SpeakerMatcherTest {

    @Test
    void normalizeAndCosineSimilarity() {
        List<Float> a = SpeakerMatcher.normalize(List.of(3f, 4f));
        assertThat(a.get(0)).isCloseTo(0.6f, within(1e-5f));
        assertThat(a.get(1)).isCloseTo(0.8f, within(1e-5f));
        assertThat(SpeakerMatcher.cosineSimilarity(a, a)).isCloseTo(1.0, within(1e-6));
        assertThat(SpeakerMatcher.cosineSimilarity(List.of(1f, 0f), List.of(0f, 1f))).isCloseTo(0.0, within(1e-6));
    }

    @Test
    void oneToOneGreedyMatchPreventsDuplicateAssignment() {
        var zhangsan = new SpeakerMatcher.ProfileCandidate(1L, "张三", List.of(1f, 0f, 0f));
        var lisi = new SpeakerMatcher.ProfileCandidate(2L, "李四", List.of(0f, 1f, 0f));

        // 说话人 0 和 1 都接近张三，但 0 更接近 -> 0 匹配张三，1 不会重复匹配张三
        Map<Integer, List<Float>> embs = Map.of(
                0, SpeakerMatcher.normalize(List.of(0.99f, 0.1f, 0f)),
                1, SpeakerMatcher.normalize(List.of(0.85f, 0.2f, 0.4f)),
                2, SpeakerMatcher.normalize(List.of(0.05f, 0.98f, 0.1f)),
                3, SpeakerMatcher.normalize(List.of(0f, 0f, 1f))
        );
        Map<Integer, SpeakerMatcher.Match> matched = SpeakerMatcher.match(embs, List.of(zhangsan, lisi), 0.6);

        assertThat(matched).containsOnlyKeys(0, 2);
        assertThat(matched.get(0).name()).isEqualTo("张三");
        assertThat(matched.get(2).name()).isEqualTo("李四");
    }

    @Test
    void blendUpdatesVoiceprintCentroidWithNormalization() {
        List<Float> merged = SpeakerMatcher.blend(List.of(1f, 0f), 1, List.of(0f, 1f));
        assertThat(merged).hasSize(2);
        assertThat(merged.get(0)).isCloseTo((float) (1 / Math.sqrt(2)), within(1e-5f));
        assertThat(merged.get(1)).isCloseTo((float) (1 / Math.sqrt(2)), within(1e-5f));
    }

    @Test
    void chunkersUseCustomSpeakerNames() {
        TranscriptSegment seg = new TranscriptSegment();
        seg.setSeq(5);
        seg.setStartMs(12_000);
        seg.setEndMs(14_000);
        seg.setSpeaker(0);
        seg.setText("下周三前把接口联调完成");

        Map<Integer, String> names = Map.of(0, "张三");
        assertThat(TranscriptChunker.formatLine(seg, names)).isEqualTo("[#5 00:12 张三] 下周三前把接口联调完成");
        var docs = RagChunker.transcriptChunks("评审会", 1L, List.of(seg), 300, 60, names);
        assertThat(docs.get(0).text()).startsWith("张三：");
    }
}

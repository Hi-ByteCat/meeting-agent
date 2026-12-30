package com.meetingagent.rag;

import com.meetingagent.rag.RagSearchService.SearchHit;
import com.meetingagent.transcript.TranscriptSegment;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RagLogicTest {

    private static TranscriptSegment seg(int seq, int speaker, String text) {
        TranscriptSegment s = new TranscriptSegment();
        s.setSeq(seq);
        s.setStartMs(seq * 1000);
        s.setEndMs(seq * 1000 + 900);
        s.setSpeaker(speaker);
        s.setText(text);
        return s;
    }

    @Test
    void chunksCoverAllSentencesWithOverlap() {
        List<TranscriptSegment> segs = new ArrayList<>();
        for (int i = 1; i <= 30; i++) {
            segs.add(seg(i, i % 2, "这是第" + i + "句话内容大概十几个字"));
        }
        List<RagDocument> docs = RagChunker.transcriptChunks("测试会议", 1L, segs, 100, 30);

        assertThat(docs).hasSizeGreaterThan(1);
        // 每句都被某个块覆盖
        for (int i = 1; i <= 30; i++) {
            int seq = i;
            assertThat(docs).anyMatch(d -> d.refs().contains(seq));
        }
        // 相邻块有重叠，且一直在前进
        for (int i = 1; i < docs.size(); i++) {
            assertThat(docs.get(i).seqFrom()).isLessThanOrEqualTo(docs.get(i - 1).seqTo());
            assertThat(docs.get(i).seqFrom()).isGreaterThan(docs.get(i - 1).seqFrom());
        }
        assertThat(docs.get(0).text()).startsWith("说话人1：");
        assertThat(docs.get(0).contextualText()).startsWith("会议：测试会议\n");
    }

    @Test
    void fillerSkippedAndLongSentenceStillChunked() {
        List<TranscriptSegment> segs = List.of(
                seg(1, 1, "嗯。"),
                seg(2, 1, "很".repeat(500)),
                seg(3, 2, "好的。"),
                seg(4, 2, "下一个话题"));
        List<RagDocument> docs = RagChunker.transcriptChunks("t", 1L, segs, 100, 30);
        // 超长句单独成块，不会死循环；语气词不出现
        assertThat(docs).hasSize(2);
        assertThat(docs.get(0).refs()).containsExactly(2);
        assertThat(docs.get(1).refs()).containsExactly(4);
    }

    @Test
    void rrfRewardsDocsFoundByBothRetrievers() {
        RagDocument d = new RagDocument(1L, "t", "TRANSCRIPT", 1, 1, 0, List.of(), List.of(), "x", null);
        List<SearchHit> bm25 = List.of(new SearchHit("a", d, 12), new SearchHit("b", d, 9), new SearchHit("c", d, 3));
        List<SearchHit> vec = List.of(new SearchHit("c", d, 0.9), new SearchHit("d", d, 0.8), new SearchHit("b", d, 0.7));

        List<SearchHit> fused = RagSearchService.rrf(List.of(bm25, vec), 60);
        // b（第 2 + 第 3）和 c（第 3 + 第 1）两路都命中，应排在只命中一路的 a（第 1）前面
        assertThat(fused).extracting(SearchHit::id).containsExactly("c", "b", "a", "d");
        assertThat(fused.get(0).score()).isEqualTo(1.0 / 63 + 1.0 / 61);
    }

    @Test
    void citedIndicesDropOutOfRange() {
        assertThat(RagChatService.citedIndices("预算 50 元[2]，抖音投放[1][2]，还有[7]和[0]", 6))
                .containsExactly(1, 2);
        assertThat(RagChatService.citedIndices(null, 6)).isEmpty();
    }

    @Test
    void 大模型拒答时_found为假() {
        assertThat(RagChatService.isRefusal(RagChatService.NOT_FOUND, List.of())).isTrue();
        assertThat(RagChatService.isRefusal("会议记录中没有找到电池容量的信息。", List.of())).isTrue();
        assertThat(RagChatService.isRefusal("", List.of())).isTrue();
        // 开头说没找到，但引用了片段、给出了相关信息：算回答
        assertThat(RagChatService.isRefusal("没有找到具体计算方法，只提到支付三倍节假日工资[2]", List.of(2))).isFalse();
        assertThat(RagChatService.isRefusal("赠品价值控制在 50 元以内[2]", List.of(2))).isFalse();
    }
}

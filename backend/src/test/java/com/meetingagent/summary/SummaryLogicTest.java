package com.meetingagent.summary;

import com.meetingagent.summary.MeetingMinutes.Todo;
import com.meetingagent.summary.MeetingMinutes.Topic;
import com.meetingagent.transcript.TranscriptSegment;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/** 切段和引用校验都是纯逻辑，不调用大模型，可以精确测试 */
class SummaryLogicTest {

    static TranscriptSegment seg(int seq, int startMs, Integer speaker, String text) {
        TranscriptSegment s = new TranscriptSegment();
        s.setSeq(seq);
        s.setStartMs(startMs);
        s.setEndMs(startMs + 1000);
        s.setSpeaker(speaker);
        s.setText(text);
        return s;
    }

    @Test
    void 格式化一行_带编号时间和说话人() {
        assertThat(TranscriptChunker.formatLine(seg(12, 323_000, 1, "我们下周上线")))
                .isEqualTo("[#12 05:23 说话人1] 我们下周上线");
        assertThat(TranscriptChunker.formatLine(seg(3, 3_723_000, null, "好")))
                .isEqualTo("[#3 1:02:03 未知] 好");
    }

    @Test
    void 纯语气词的句子被跳过() {
        assertThat(TranscriptChunker.isFiller("嗯，")).isTrue();
        assertThat(TranscriptChunker.isFiller("啊啊。")).isTrue();
        assertThat(TranscriptChunker.isFiller("好的。")).isTrue();
        assertThat(TranscriptChunker.isFiller("好的，我来负责")).isFalse();

        var chunks = TranscriptChunker.split(List.of(seg(0, 0, 0, "嗯，"), seg(1, 1000, 0, "开始开会")), 1000);
        assertThat(chunks).hasSize(1);
        assertThat(chunks.get(0).fromSeq()).isEqualTo(1);
        assertThat(chunks.get(0).text()).doesNotContain("嗯，");
    }

    @Test
    void 按字数切段_不切断句子_编号范围连续() {
        List<TranscriptSegment> segs = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            segs.add(seg(i, i * 1000, i % 2, "这是第" + i + "句话内容内容"));  // 每行约 30 字
        }
        var chunks = TranscriptChunker.split(segs, 100);

        assertThat(chunks.size()).isGreaterThan(1);
        assertThat(chunks).allSatisfy(c -> assertThat(c.text().length()).isLessThanOrEqualTo(100));
        assertThat(chunks.get(0).fromSeq()).isEqualTo(0);
        assertThat(chunks.get(chunks.size() - 1).toSeq()).isEqualTo(9);
        for (int i = 1; i < chunks.size(); i++) {
            assertThat(chunks.get(i).fromSeq()).isEqualTo(chunks.get(i - 1).toSeq() + 1);
        }
    }

    @Test
    void 短会议只有一段() {
        var chunks = TranscriptChunker.split(List.of(seg(0, 0, 0, "第一句"), seg(1, 1000, 1, "第二句")), 8000);
        assertThat(chunks).hasSize(1);
    }

    @Test
    void 清洗_过滤越界引用并计数() {
        var m = new MeetingMinutes("概述",
                List.of(new Topic("议题一", "要点", null, Arrays.asList(5, 999, 5, -1, null, 3))),
                List.of(new Todo("整理报告", "说话人1", "下周五", List.of(2, 100))));
        AtomicInteger invalid = new AtomicInteger();

        var r = MinutesGenerator.sanitize(m, 0, 50, invalid);

        assertThat(r.topics().get(0).refs()).containsExactly(3, 5);   // 去重、排序、去掉越界
        assertThat(r.topics().get(0).conclusions()).isEmpty();          // null 变空列表
        assertThat(r.todos().get(0).refs()).containsExactly(2);
        assertThat(invalid.get()).isEqualTo(4);                         // 999、-1、null、100
    }

    @Test
    void 清洗_去掉空议题和空待办_字符串null视为没有() {
        var m = new MeetingMinutes("概述",
                Arrays.asList(new Topic(" ", "x", List.of(), List.of()), null, new Topic("有效议题", "x", List.of(), List.of())),
                List.of(new Todo("", null, null, List.of()), new Todo("写方案", "null", " ", List.of())));

        var r = MinutesGenerator.sanitize(m, 0, 10, new AtomicInteger());

        assertThat(r.topics()).extracting(Topic::title).containsExactly("有效议题");
        assertThat(r.todos()).hasSize(1);
        assertThat(r.todos().get(0).owner()).isNull();
        assertThat(r.todos().get(0).due()).isNull();
    }
}

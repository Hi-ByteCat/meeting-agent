package com.meetingagent.transcript;

import com.meetingagent.transcript.TranscriptCorrector.CorrectionList.Item;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** 校对结果的过滤和防护规则（不调大模型） */
class TranscriptCorrectorTest {

    static TranscriptSegment seg(int seq, String text) {
        TranscriptSegment s = new TranscriptSegment();
        s.setSeq(seq);
        s.setText(text);
        return s;
    }

    @Test
    void 编辑距离和归一化() {
        assertThat(TranscriptCorrector.editDistance("赔产假", "陪产假")).isEqualTo(1);
        assertThat(TranscriptCorrector.editDistance("", "abc")).isEqualTo(3);
        assertThat(TranscriptCorrector.editDistance("双十一", "双十一")).isZero();
        assertThat(TranscriptCorrector.normalize("嗯，好的！OK 1")).isEqualTo("嗯好的ok1");
    }

    @Test
    void 防护_小改通过_改写和删空被拒() {
        // 同音字：改 1 个字
        assertThat(TranscriptCorrector.guard("男员工还有赔产假吗", "男员工还有陪产假吗", 0.3)).isNull();
        // 短句至少允许改 2 个字（"带宝盒"→"盲盒"）
        assertThat(TranscriptCorrector.guard("带宝盒", "盲盒", 0.3)).isNull();
        // 删掉语气词、重写句式：改动超过 30%
        assertThat(TranscriptCorrector.guard("嗯就是呃我们那个先看看吧", "我们先看看", 0.3)).isEqualTo("改动过大");
        assertThat(TranscriptCorrector.guard("嗯", "，", 0.3)).isEqualTo("改成了空句");
    }

    @Test
    void 过滤_编造编号_重复_只改标点_改动过大() {
        Map<Integer, TranscriptSegment> bySeq = Stream.of(
                        seg(0, "男员工还有赔产假吗"), seg(1, "好的。"), seg(2, "嗯就是呃我们那个先看看吧"))
                .collect(Collectors.toMap(TranscriptSegment::getSeq, Function.identity()));
        List<Item> raw = List.of(
                new Item(0, "男员工还有陪产假吗？"),   // 通过
                new Item(0, "男员工还有陪产假吗"),     // 重复编号，丢弃
                new Item(1, "好的！"),                 // 只改了标点，不算修改
                new Item(2, "我们先看看"),             // 改动过大，拒绝
                new Item(99, "编造的句子"),            // 编号不存在
                new Item(null, "没有编号"));

        TranscriptCorrector.Selection sel = TranscriptCorrector.select(raw, bySeq, 0.3);

        assertThat(sel.accepted()).containsExactly(
                new TranscriptCorrector.Correction(0, "男员工还有赔产假吗", "男员工还有陪产假吗？"));
        assertThat(sel.rejected()).isEqualTo(1);
    }

    @Test
    void 清理机械卡顿叠字_保留笑声和自然应答() {
        assertThat(TranscriptCorrector.cleanStutter("公公公公交路地铁公交都还不方便。"))
                .isEqualTo("公交路地铁公交都还不方便。");
        assertThat(TranscriptCorrector.cleanStutter("三三三环以内太贵了"))
                .isEqualTo("三环以内太贵了");
        assertThat(TranscriptCorrector.cleanStutter("对对对，好好好，哈哈哈哈"))
                .isEqualTo("对对对，好好好，哈哈哈哈");
    }

    @Test
    void 关键词去重_去掉重复父词与方位修饰重复() {
        List<String> terms = List.of("尼尔公司", "三环", "东三环", "东四环", "会议室", "大会议室", "小会议室", "社保", "社保局");
        assertThat(TranscriptCorrector.dedupTerms(terms, 20))
                .containsExactly("尼尔公司", "东三环", "东四环", "大会议室", "小会议室", "社保", "社保局");
    }
}

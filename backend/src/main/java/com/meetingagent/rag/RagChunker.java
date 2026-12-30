package com.meetingagent.rag;

import com.meetingagent.speaker.SpeakerService;
import com.meetingagent.summary.MeetingMinutes;
import com.meetingagent.summary.TodoItem;
import com.meetingagent.summary.TranscriptChunker;
import com.meetingagent.transcript.TranscriptSegment;
import com.meetingagent.vision.MeetingKeyframe;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 把一场会议切成检索单元（chunk）。
 *
 * 切块大小怎么定（RAG 面试必问）：
 *   - 太大：一块里混了好几个话题，向量被"平均"掉，和具体问题的相似度反而低；塞给大模型的无关内容也多
 *   - 太小：一句"对，五十块以内"脱离上下文没法理解，也检索不到
 *   会议对话一句平均十几个字，这里取约 300 字一块（十几到二十句），实测效果较好。
 *
 * 为什么要重叠：答案正好落在两块交界处时，重叠部分能保证至少有一块包含完整的上下文。
 */
public final class RagChunker {

    private RagChunker() {
    }

    public static List<RagDocument> transcriptChunks(String title, Long meetingId, List<TranscriptSegment> segments,
                                                     int targetChars, int overlapChars) {
        return transcriptChunks(title, meetingId, segments, targetChars, overlapChars, Map.of());
    }

    public static List<RagDocument> transcriptChunks(String title, Long meetingId, List<TranscriptSegment> segments,
                                                     int targetChars, int overlapChars,
                                                     Map<Integer, String> speakerNames) {
        List<TranscriptSegment> segs = segments.stream()
                .filter(s -> !TranscriptChunker.isFiller(s.getText()))
                .toList();
        List<RagDocument> docs = new ArrayList<>();
        int start = 0;
        while (start < segs.size()) {
            int end = start, chars = 0;
            while (end < segs.size() && (chars < targetChars || end == start)) {
                chars += segs.get(end).getText().length();
                end++;
            }
            docs.add(toDoc(title, meetingId, segs.subList(start, end), speakerNames));
            if (end >= segs.size()) {
                break;
            }
            // 下一块从"往回数 overlapChars 个字"的那句开始，但至少前进一句，避免死循环
            int next = end, back = 0;
            while (next - 1 > start && back + segs.get(next - 1).getText().length() <= overlapChars) {
                back += segs.get(next - 1).getText().length();
                next--;
            }
            start = next;
        }
        return docs;
    }

    /** 连续同一个人说的话合并成一行，减少"说话人N："标签的重复 */
    private static RagDocument toDoc(String title, Long meetingId, List<TranscriptSegment> window,
                                     Map<Integer, String> speakerNames) {
        StringBuilder sb = new StringBuilder();
        Integer last = Integer.MIN_VALUE;
        for (TranscriptSegment s : window) {
            if (!Objects.equals(s.getSpeaker(), last)) {
                if (!sb.isEmpty()) {
                    sb.append('\n');
                }
                sb.append(SpeakerService.resolveName(s.getSpeaker(), speakerNames)).append("：");
                last = s.getSpeaker();
            }
            sb.append(s.getText());
        }
        List<Integer> speakers = window.stream().map(TranscriptSegment::getSpeaker).filter(Objects::nonNull)
                .distinct().sorted().toList();
        List<Integer> refs = window.stream().map(TranscriptSegment::getSeq).toList();
        return new RagDocument(meetingId, title, RagDocument.TRANSCRIPT, refs.get(0), refs.get(refs.size() - 1),
                window.get(0).getStartMs(), speakers, refs, sb.toString(), null);
    }

    /** 纪要里的议题和待办也各作为一个检索单元 */
    public static List<RagDocument> summaryChunks(String title, Long meetingId, MeetingMinutes minutes,
                                                  List<TodoItem> todos, List<TranscriptSegment> segments) {
        Map<Integer, TranscriptSegment> bySeq = segments.stream()
                .collect(Collectors.toMap(TranscriptSegment::getSeq, Function.identity(), (a, b) -> a));
        List<RagDocument> docs = new ArrayList<>();
        for (MeetingMinutes.Topic t : minutes.topics()) {
            String text = "议题：" + t.title() + "\n" + t.summary()
                    + (t.conclusions().isEmpty() ? "" : "\n结论：" + String.join("；", t.conclusions()));
            docs.add(refDoc(title, meetingId, RagDocument.TOPIC, text, t.refs(), bySeq));
        }
        for (TodoItem t : todos) {
            String text = "待办：" + t.getTask()
                    + "（负责人：" + (t.getOwner() == null ? "未指定" : t.getOwner())
                    + "，截止：" + (t.getDueText() == null ? "未指定" : t.getDueText()) + "）";
            List<Integer> refs = t.getRefs() == null || t.getRefs().isBlank() ? List.of()
                    : Arrays.stream(t.getRefs().split(",")).map(String::trim).map(Integer::valueOf).toList();
            docs.add(refDoc(title, meetingId, RagDocument.TODO, text, refs, bySeq));
        }
        return docs;
    }

    private static RagDocument refDoc(String title, Long meetingId, String kind, String text, List<Integer> refs,
                                      Map<Integer, TranscriptSegment> bySeq) {
        List<TranscriptSegment> refSegs = refs.stream().map(bySeq::get).filter(Objects::nonNull).toList();
        Integer from = refs.isEmpty() ? null : refs.stream().min(Integer::compare).orElse(null);
        Integer to = refs.isEmpty() ? null : refs.stream().max(Integer::compare).orElse(null);
        Integer startMs = refSegs.isEmpty() ? null : refSegs.get(0).getStartMs();
        List<Integer> speakers = new ArrayList<>(refSegs.stream().map(TranscriptSegment::getSpeaker)
                .filter(Objects::nonNull).collect(Collectors.toCollection(LinkedHashSet::new)));
        return new RagDocument(meetingId, title, kind, from, to, startMs, speakers, refs, text, null);
    }

    /** 视频会议关键帧（PPT / 共享屏幕）VLM 解析内容也作为独立检索单元，补齐多模态 RAG */
    public static List<RagDocument> keyframeChunks(String title, Long meetingId, List<MeetingKeyframe> keyframes) {
        if (keyframes == null || keyframes.isEmpty()) {
            return List.of();
        }
        List<RagDocument> docs = new ArrayList<>();
        for (MeetingKeyframe kf : keyframes) {
            if (kf.getCaption() == null || kf.getCaption().isBlank()) {
                continue;
            }
            int sec = Math.max(0, kf.getTimestampMs() == null ? 0 : kf.getTimestampMs()) / 1000;
            String clock = String.format("%02d:%02d", sec / 60, sec % 60);
            String text = "屏幕画面（" + clock + "）：\n" + kf.getCaption().trim();
            docs.add(new RagDocument(meetingId, title, RagDocument.KEYFRAME, kf.getSeq(), kf.getSeq(),
                    kf.getTimestampMs(), List.of(), List.of(), text, null));
        }
        return docs;
    }
}

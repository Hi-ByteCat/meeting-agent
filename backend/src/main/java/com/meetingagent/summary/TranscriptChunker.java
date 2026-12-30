package com.meetingagent.summary;

import com.meetingagent.speaker.SpeakerService;
import com.meetingagent.transcript.TranscriptSegment;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 把转写结果整理成给大模型看的文本，并按长度切段。
 *
 * 每行格式：[#12 05:23 说话人1] 内容
 *   - #12 是句子编号：模型在 refs 里引用它，我们再用编号找回原句和时间，实现"出处可追溯"
 *   - 时间和说话人帮助模型理解谁在什么时候说了什么
 *
 * 切段规则：按句子边界切，不会把一句话切成两半；每段不超过 maxChars 个字。
 */
public final class TranscriptChunker {

    /** 只有语气词的句子（"嗯，"、"啊。"）对纪要没有信息量，去掉能省不少 token */
    private static final Pattern FILLER_ONLY = Pattern.compile("^[嗯啊呃哦噢唉额诶哎对是好的\\s，。？！、,.?!]*$");

    public record Chunk(int fromSeq, int toSeq, String text) {
    }

    private TranscriptChunker() {
    }

    public static boolean isFiller(String text) {
        return text == null || FILLER_ONLY.matcher(text).matches();
    }

    public static String formatLine(TranscriptSegment s) {
        return formatLine(s, Map.of());
    }

    public static String formatLine(TranscriptSegment s, Map<Integer, String> speakerNames) {
        int sec = s.getStartMs() / 1000;
        String time = sec >= 3600
                ? String.format("%d:%02d:%02d", sec / 3600, sec / 60 % 60, sec % 60)
                : String.format("%02d:%02d", sec / 60, sec % 60);
        String speaker = SpeakerService.resolveName(s.getSpeaker(), speakerNames);
        return "[#" + s.getSeq() + " " + time + " " + speaker + "] " + s.getText();
    }

    public static List<Chunk> split(List<TranscriptSegment> segments, int maxChars) {
        return split(segments, maxChars, Map.of());
    }

    public static List<Chunk> split(List<TranscriptSegment> segments, int maxChars, Map<Integer, String> speakerNames) {
        List<Chunk> chunks = new ArrayList<>();
        StringBuilder buf = new StringBuilder();
        int from = -1, to = -1;
        for (TranscriptSegment s : segments) {
            if (isFiller(s.getText())) {
                continue;
            }
            String line = formatLine(s, speakerNames);
            if (!buf.isEmpty() && buf.length() + line.length() + 1 > maxChars) {
                chunks.add(new Chunk(from, to, buf.toString()));
                buf.setLength(0);
                from = -1;
            }
            if (from < 0) {
                from = s.getSeq();
            }
            to = s.getSeq();
            buf.append(line).append('\n');
        }
        if (!buf.isEmpty()) {
            chunks.add(new Chunk(from, to, buf.toString()));
        }
        return chunks;
    }
}

package com.meetingagent.meeting;

import com.meetingagent.common.BizException;
import com.meetingagent.speaker.SpeakerService;
import com.meetingagent.summary.SummaryService;
import com.meetingagent.summary.SummaryVO;
import com.meetingagent.transcript.SegmentVO;
import com.meetingagent.transcript.TranscriptService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 会议导出：支持 Markdown 纪要（.md）、SRT 字幕（.srt）、带时间戳逐字稿（.txt）。
 */
@Service
@RequiredArgsConstructor
public class MeetingExportService {

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final TranscriptService transcriptService;
    private final SummaryService summaryService;

    public record ExportFile(String filename, String contentType, byte[] bytes) {
    }

    public ExportFile export(Meeting meeting, String format) {
        String fmt = format == null ? "md" : format.trim().toLowerCase();
        String safeName = sanitizeFilename(meeting.getTitle());
        List<SegmentVO> segments = transcriptService.listSegments(meeting.getId());
        return switch (fmt) {
            case "md", "markdown" -> {
                SummaryVO summary = null;
                try {
                    summary = summaryService.get(meeting.getId());
                } catch (BizException ignored) {
                    // 纪要尚未生成时仍允许导出基础信息与逐字稿
                }
                String content = renderMarkdown(meeting, summary, segments);
                yield new ExportFile(safeName + ".md", "text/markdown; charset=UTF-8",
                        content.getBytes(StandardCharsets.UTF_8));
            }
            case "srt" -> {
                String content = renderSrt(segments);
                yield new ExportFile(safeName + ".srt", "application/x-subrip; charset=UTF-8",
                        content.getBytes(StandardCharsets.UTF_8));
            }
            case "txt" -> {
                String content = renderTxt(meeting, segments);
                yield new ExportFile(safeName + ".txt", "text/plain; charset=UTF-8",
                        content.getBytes(StandardCharsets.UTF_8));
            }
            default -> throw BizException.badRequest("不支持的导出格式：" + format + "（可选 md / srt / txt）");
        };
    }

    public static String renderMarkdown(Meeting m, SummaryVO summary, List<SegmentVO> segments) {
        StringBuilder sb = new StringBuilder();
        sb.append("# ").append(m.getTitle()).append("\n\n");
        if (m.getCreatedAt() != null) {
            sb.append("- **创建时间**：").append(m.getCreatedAt().format(DATE_FMT)).append("\n");
        }
        if (m.getDurationSec() != null) {
            sb.append("- **时长**：").append(formatClock(m.getDurationSec() * 1000)).append("\n");
        }
        if (StringUtils.hasText(m.getTerms())) {
            sb.append("- **会议术语**：").append(m.getTerms()).append("\n");
        }
        sb.append("\n");

        if (summary != null) {
            sb.append("## 会议概述\n\n").append(summary.overview()).append("\n\n");
            if (summary.topics() != null && !summary.topics().isEmpty()) {
                sb.append("## 讨论议题\n\n");
                for (int i = 0; i < summary.topics().size(); i++) {
                    SummaryVO.TopicVO t = summary.topics().get(i);
                    sb.append("### ").append(i + 1).append(". ").append(t.title()).append("\n\n");
                    if (StringUtils.hasText(t.summary())) {
                        sb.append(t.summary()).append("\n\n");
                    }
                    if (t.conclusions() != null && !t.conclusions().isEmpty()) {
                        sb.append("**结论：**\n");
                        for (String c : t.conclusions()) {
                            sb.append("- ").append(c).append("\n");
                        }
                        sb.append("\n");
                    }
                    if (t.refs() != null && !t.refs().isEmpty()) {
                        sb.append("> **原话出处：**\n");
                        for (SummaryVO.RefVO r : t.refs()) {
                            sb.append("> - `").append(formatClock(r.startMs())).append("` ")
                                    .append(resolveDisplay(r.speaker(), r.speakerName())).append("：")
                                    .append(r.text()).append("\n");
                        }
                        sb.append("\n");
                    }
                }
            }
            if (summary.todos() != null && !summary.todos().isEmpty()) {
                sb.append("## 待办事项\n\n");
                for (SummaryVO.TodoVO td : summary.todos()) {
                    String mark = "DONE".equals(td.status()) ? "x" : " ";
                    sb.append("- [").append(mark).append("] ").append(td.task());
                    if (StringUtils.hasText(td.owner()) || StringUtils.hasText(td.due())) {
                        sb.append("（");
                        if (StringUtils.hasText(td.owner())) {
                            sb.append("负责人：").append(td.owner());
                        }
                        if (StringUtils.hasText(td.owner()) && StringUtils.hasText(td.due())) {
                            sb.append("，");
                        }
                        if (StringUtils.hasText(td.due())) {
                            sb.append("截止：").append(td.due());
                        }
                        sb.append("）");
                    }
                    sb.append("\n");
                }
                sb.append("\n");
            }
        } else if (segments != null && !segments.isEmpty()) {
            sb.append("## 转写稿\n\n");
            for (SegmentVO s : segments) {
                sb.append("- `").append(formatClock(s.startMs())).append("` **")
                        .append(resolveDisplay(s.speaker(), s.speakerName())).append("**：")
                        .append(s.text()).append("\n");
            }
        }
        return sb.toString();
    }

    public static String renderSrt(List<SegmentVO> segments) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < segments.size(); i++) {
            SegmentVO s = segments.get(i);
            int endMs = Math.max(s.endMs(), s.startMs() + 500);
            sb.append(i + 1).append("\n")
                    .append(formatSrtTime(s.startMs())).append(" --> ").append(formatSrtTime(endMs)).append("\n")
                    .append("[").append(resolveDisplay(s.speaker(), s.speakerName())).append("] ")
                    .append(s.text()).append("\n\n");
        }
        return sb.toString();
    }

    public static String renderTxt(Meeting m, List<SegmentVO> segments) {
        StringBuilder sb = new StringBuilder();
        sb.append(m.getTitle()).append("\n");
        sb.append("=".repeat(Math.min(40, Math.max(10, m.getTitle().length() * 2)))).append("\n\n");
        for (SegmentVO s : segments) {
            sb.append("[").append(formatClock(s.startMs())).append(" ")
                    .append(resolveDisplay(s.speaker(), s.speakerName())).append("] ")
                    .append(s.text()).append("\n");
        }
        return sb.toString();
    }

    static String formatSrtTime(int ms) {
        int clamped = Math.max(0, ms);
        int hours = clamped / 3_600_000;
        int minutes = (clamped % 3_600_000) / 60_000;
        int seconds = (clamped % 60_000) / 1000;
        int millis = clamped % 1000;
        return String.format("%02d:%02d:%02d,%03d", hours, minutes, seconds, millis);
    }

    private static String formatClock(int ms) {
        int sec = Math.max(0, ms) / 1000;
        return sec >= 3600
                ? String.format("%d:%02d:%02d", sec / 3600, sec / 60 % 60, sec % 60)
                : String.format("%02d:%02d", sec / 60, sec % 60);
    }

    private static String resolveDisplay(Integer speaker, String speakerName) {
        return StringUtils.hasText(speakerName) ? speakerName.trim() : SpeakerService.resolveName(speaker, null);
    }

    private static String sanitizeFilename(String name) {
        String clean = (name == null ? "meeting" : name).replaceAll("[\\\\/:*?\"<>|\\r\\n]", "_").trim();
        return clean.isEmpty() ? "meeting" : clean;
    }
}

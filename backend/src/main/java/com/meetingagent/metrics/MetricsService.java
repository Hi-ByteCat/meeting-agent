package com.meetingagent.metrics;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.meetingagent.glossary.GlossaryTermMapper;
import com.meetingagent.meeting.Meeting;
import com.meetingagent.meeting.MeetingMapper;
import com.meetingagent.meeting.MeetingStatus;
import com.meetingagent.reminder.Reminder;
import com.meetingagent.reminder.ReminderMapper;
import com.meetingagent.speaker.VoiceprintProfileMapper;
import com.meetingagent.summary.MeetingSummary;
import com.meetingagent.summary.MeetingSummaryMapper;
import com.meetingagent.summary.TodoItem;
import com.meetingagent.summary.TodoItemMapper;
import com.meetingagent.transcript.TranscriptSegment;
import com.meetingagent.transcript.TranscriptSegmentMapper;
import com.meetingagent.vision.MeetingKeyframeMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 统计看板：汇总会议数量、转写 RTF、校对改动率、纪要 Token 成本与无效引用率、待办/声纹/术语等资产统计。
 */
@Service
@RequiredArgsConstructor
public class MetricsService {

    private final MeetingMapper meetingMapper;
    private final TranscriptSegmentMapper segmentMapper;
    private final MeetingSummaryMapper summaryMapper;
    private final TodoItemMapper todoMapper;
    private final ReminderMapper reminderMapper;
    private final VoiceprintProfileMapper voiceprintMapper;
    private final GlossaryTermMapper glossaryMapper;
    private final MeetingKeyframeMapper keyframeMapper;

    /** 默认按 DeepSeek-Chat 约 2 元/百万输入、8 元/百万输出估算，可通过配置覆盖 */
    @Value("${app.metrics.input-price-per-million:2.0}")
    private double inputPricePerMillion;

    @Value("${app.metrics.output-price-per-million:8.0}")
    private double outputPricePerMillion;

    @Value("${app.asr.provider:local}")
    private String asrProvider;

    public record MeetingMetricRow(Long id, String title, MeetingStatus status, Integer durationSec,
                                   Integer asrElapsedMs, Double rtf, Integer promptTokens,
                                   Integer completionTokens, Integer invalidRefs, LocalDateTime createdAt) {
    }

    public record OverviewVO(
            long totalMeetings,
            long doneMeetings,
            long failedMeetings,
            long totalDurationSec,
            double avgRtf,
            long totalSegments,
            long correctedSegments,
            double correctionRate,
            long totalPromptTokens,
            long totalCompletionTokens,
            double estimatedCostCny,
            long totalInvalidRefs,
            long totalTodos,
            long doneTodos,
            long pendingReminders,
            long voiceprintCount,
            long glossaryCount,
            long keyframeCount,
            String asrProvider,
            List<MeetingMetricRow> recentMeetings) {
    }

    public OverviewVO overview() {
        List<Meeting> meetings = meetingMapper.selectList(new LambdaQueryWrapper<Meeting>()
                .orderByDesc(Meeting::getId));
        long totalMeetings = meetings.size();
        long doneMeetings = meetings.stream().filter(m -> m.getStatus() == MeetingStatus.DONE).count();
        long failedMeetings = meetings.stream().filter(m -> m.getStatus() == MeetingStatus.FAILED).count();
        long totalDurationSec = meetings.stream()
                .mapToLong(m -> m.getDurationSec() == null ? 0 : m.getDurationSec()).sum();

        long rtfDurMs = 0;
        long rtfElapsedMs = 0;
        for (Meeting m : meetings) {
            if (m.getDurationSec() != null && m.getDurationSec() > 0 && m.getAsrElapsedMs() != null) {
                rtfDurMs += m.getDurationSec() * 1000L;
                rtfElapsedMs += m.getAsrElapsedMs();
            }
        }
        double avgRtf = rtfDurMs > 0 ? round3((double) rtfElapsedMs / rtfDurMs) : 0.0;

        long totalSegments = segmentMapper.selectCount(null);
        long correctedSegments = segmentMapper.selectCount(new LambdaQueryWrapper<TranscriptSegment>()
                .isNotNull(TranscriptSegment::getRawText));
        double correctionRate = totalSegments > 0 ? round4((double) correctedSegments / totalSegments) : 0.0;

        List<MeetingSummary> summaries = summaryMapper.selectList(null);
        Map<Long, MeetingSummary> summaryByMeeting = summaries.stream()
                .collect(Collectors.toMap(MeetingSummary::getMeetingId, Function.identity(), (a, b) -> b));
        long promptTokens = summaries.stream().mapToLong(s -> s.getPromptTokens() == null ? 0 : s.getPromptTokens()).sum();
        long completionTokens = summaries.stream().mapToLong(s -> s.getCompletionTokens() == null ? 0 : s.getCompletionTokens()).sum();
        long invalidRefs = summaries.stream().mapToLong(s -> s.getInvalidRefs() == null ? 0 : s.getInvalidRefs()).sum();
        double cost = round4(promptTokens / 1_000_000.0 * inputPricePerMillion
                + completionTokens / 1_000_000.0 * outputPricePerMillion);

        long totalTodos = todoMapper.selectCount(null);
        long doneTodos = todoMapper.selectCount(new LambdaQueryWrapper<TodoItem>()
                .eq(TodoItem::getStatus, TodoItem.DONE));
        long pendingReminders = reminderMapper.selectCount(new LambdaQueryWrapper<Reminder>()
                .eq(Reminder::getStatus, Reminder.PENDING));
        long voiceprintCount = voiceprintMapper.selectCount(null);
        long glossaryCount = glossaryMapper.selectCount(null);
        long keyframeCount = keyframeMapper.selectCount(null);

        List<MeetingMetricRow> recent = meetings.stream().limit(10).map(m -> {
            MeetingSummary s = summaryByMeeting.get(m.getId());
            Double rtf = (m.getDurationSec() != null && m.getDurationSec() > 0 && m.getAsrElapsedMs() != null)
                    ? round3((double) m.getAsrElapsedMs() / (m.getDurationSec() * 1000.0)) : null;
            return new MeetingMetricRow(m.getId(), m.getTitle(), m.getStatus(), m.getDurationSec(),
                    m.getAsrElapsedMs(), rtf,
                    s == null ? null : s.getPromptTokens(),
                    s == null ? null : s.getCompletionTokens(),
                    s == null ? null : s.getInvalidRefs(),
                    m.getCreatedAt());
        }).toList();

        return new OverviewVO(totalMeetings, doneMeetings, failedMeetings, totalDurationSec, avgRtf,
                totalSegments, correctedSegments, correctionRate,
                promptTokens, completionTokens, cost, invalidRefs,
                totalTodos, doneTodos, pendingReminders,
                voiceprintCount, glossaryCount, keyframeCount,
                asrProvider, recent);
    }

    private static double round3(double v) {
        return Math.round(v * 1000.0) / 1000.0;
    }

    private static double round4(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }
}

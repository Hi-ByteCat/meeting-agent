package com.meetingagent.reminder;

import com.meetingagent.meeting.Meeting;
import com.meetingagent.meeting.MeetingExportService;
import com.meetingagent.summary.SummaryVO;
import com.meetingagent.transcript.SegmentVO;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ExportAndWebhookTest {

    @Test
    void markdownSrtAndTxtExportFormatCorrectly() {
        Meeting m = new Meeting();
        m.setId(1L);
        m.setTitle("星火周例会");
        m.setDurationSec(125);
        m.setCreatedAt(LocalDateTime.of(2026, 12, 30, 10, 0));

        List<SegmentVO> segs = List.of(
                new SegmentVO(0, 1_250, 4_500, 0, "张三", "我们下周五上线。", null),
                new SegmentVO(1, 65_000, 68_200, 1, null, "收到，我来跟进测试。", null)
        );
        SummaryVO summary = new SummaryVO(1L, "确认了星火项目上线时间。",
                List.of(new SummaryVO.TopicVO("上线排期", "讨论上线窗口", List.of("下周五发布"),
                        List.of(new SummaryVO.RefVO(0, 1_250, 0, "张三", "我们下周五上线。")))),
                List.of(new SummaryVO.TodoVO(10L, "跟进测试", "说话人1", "下周五", "OPEN", List.of())),
                new SummaryVO.Stats("deepseek-chat", 1, 100, 50, 800, 0),
                LocalDateTime.of(2026, 12, 30, 10, 5));

        String md = MeetingExportService.renderMarkdown(m, summary, segs);
        assertThat(md).contains("# 星火周例会", "## 会议概述", "### 1. 上线排期", "张三：我们下周五上线。", "- [ ] 跟进测试");

        String srt = MeetingExportService.renderSrt(segs);
        assertThat(srt).contains("00:00:01,250 --> 00:00:04,500", "[张三] 我们下周五上线。", "00:01:05,000 --> 00:01:08,200");

        String txt = MeetingExportService.renderTxt(m, segs);
        assertThat(txt).contains("[00:01 张三] 我们下周五上线。", "[01:05 说话人1] 收到，我来跟进测试。");
    }

    @Test
    void reminderIcsAndWebhookPayloads() {
        Reminder r = new Reminder();
        r.setId(7L);
        r.setContent("发周报");
        r.setRemindAt(LocalDateTime.of(2026, 12, 31, 9, 30));

        String ics = ReminderService.buildIcs(r);
        assertThat(ics).contains("BEGIN:VCALENDAR", "UID:reminder-7@meeting-agent",
                "DTSTART;TZID=Asia/Shanghai:20261231T093000", "SUMMARY:发周报");

        Map<String, Object> feishu = WebhookNotifier.buildPayload("FEISHU", "提醒", "发周报", "2026-12-31 09:30", "sec", 1700000000L);
        assertThat(feishu).containsKeys("msg_type", "content", "timestamp", "sign");
        assertThat(feishu.get("msg_type")).isEqualTo("text");

        Map<String, Object> wecom = WebhookNotifier.buildPayload("WECOM", "提醒", "发周报", "2026-12-31 09:30", null, 1700000000L);
        assertThat(wecom.get("msgtype")).isEqualTo("text");
    }
}

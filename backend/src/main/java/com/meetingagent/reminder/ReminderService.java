package com.meetingagent.reminder;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.meetingagent.common.BizException;
import com.meetingagent.summary.TodoItemMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;

/**
 * 提醒：保存在 MySQL，定时任务每 10 秒扫一次到期的提醒并推送。
 *
 * 为什么不怕重复推送（面试常问"定时任务部署多台怎么办"）：
 * 推送前先用条件更新 status: PENDING → SENT 抢占，只有更新成功（影响 1 行）的那台才推送，
 * 和第 3 步转写任务防重复是同一个思路，不需要分布式锁。
 *
 * 另一种做法是 Redis 有序集合（ZSET，分数 = 提醒时间戳）做延时队列，精度更高、不用轮询数据库；
 * 这里提醒量小，精度 10 秒够用，用数据库更简单，也不怕 Redis 数据丢失。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReminderService {

    public static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    public static final DateTimeFormatter FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final ReminderMapper reminderMapper;
    private final TodoItemMapper todoMapper;
    private final NotificationHub notificationHub;
    private final WebhookNotifier webhookNotifier;

    public record ReminderVO(Long id, String content, String remindAt, Long todoId, String status, String sentAt) {
        static ReminderVO from(Reminder r) {
            return new ReminderVO(r.getId(), r.getContent(), r.getRemindAt().format(FORMAT), r.getTodoId(),
                    r.getStatus(), r.getSentAt() == null ? null : r.getSentAt().format(FORMAT));
        }
    }

    /** remindAt 格式 yyyy-MM-dd HH:mm（北京时间），必须晚于当前时间 */
    public ReminderVO create(String content, String remindAt, Long todoId, String conversationId) {
        if (!StringUtils.hasText(content) || content.length() > 500) {
            throw BizException.badRequest("提醒内容不能为空，且不超过 500 字");
        }
        LocalDateTime at;
        try {
            at = LocalDateTime.parse(remindAt == null ? "" : remindAt.trim(), FORMAT);
        } catch (DateTimeParseException e) {
            throw BizException.badRequest("提醒时间格式应为 yyyy-MM-dd HH:mm，收到：" + remindAt);
        }
        LocalDateTime now = LocalDateTime.now(ZONE);
        if (!at.isAfter(now)) {
            throw BizException.badRequest("提醒时间必须晚于当前时间（现在是 " + now.format(FORMAT) + "）");
        }
        if (todoId != null && todoMapper.selectById(todoId) == null) {
            throw BizException.notFound("待办不存在：" + todoId);
        }
        Reminder r = new Reminder();
        r.setContent(content.trim());
        r.setRemindAt(at);
        r.setTodoId(todoId);
        r.setConversationId(conversationId);
        r.setStatus(Reminder.PENDING);
        reminderMapper.insert(r);
        log.info("已创建提醒 {}：{} @ {}", r.getId(), r.getContent(), at.format(FORMAT));
        return ReminderVO.from(reminderMapper.selectById(r.getId()));
    }

    public List<ReminderVO> list(String status) {
        return reminderMapper.selectList(new LambdaQueryWrapper<Reminder>()
                        .eq(StringUtils.hasText(status), Reminder::getStatus, status == null ? null : status.toUpperCase())
                        .orderByAsc(Reminder::getRemindAt).last("LIMIT 100"))
                .stream().map(ReminderVO::from).toList();
    }

    public void cancel(Long id) {
        int n = reminderMapper.update(new LambdaUpdateWrapper<Reminder>()
                .eq(Reminder::getId, id).eq(Reminder::getStatus, Reminder.PENDING)
                .set(Reminder::getStatus, Reminder.CANCELLED));
        if (n == 0) {
            throw BizException.conflict("提醒不存在或已经发送 / 取消：" + id);
        }
    }

    /** 导出单条提醒为标准 iCalendar (.ics)，可直接导入系统/Outlook/Apple 日历 */
    public String exportIcs(Long id) {
        Reminder r = reminderMapper.selectById(id);
        if (r == null) {
            throw BizException.notFound("提醒不存在：" + id);
        }
        return buildIcs(r);
    }

    static String buildIcs(Reminder r) {
        DateTimeFormatter icsFmt = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss");
        String start = r.getRemindAt().format(icsFmt);
        String end = r.getRemindAt().plusMinutes(15).format(icsFmt);
        String summary = (r.getContent() == null ? "会议提醒" : r.getContent())
                .replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,").replace("\n", "\\n");
        return "BEGIN:VCALENDAR\r\n"
                + "VERSION:2.0\r\n"
                + "PRODID:-//Meeting Agent//Reminder//CN\r\n"
                + "BEGIN:VEVENT\r\n"
                + "UID:reminder-" + r.getId() + "@meeting-agent\r\n"
                + "DTSTART;TZID=Asia/Shanghai:" + start + "\r\n"
                + "DTEND;TZID=Asia/Shanghai:" + end + "\r\n"
                + "SUMMARY:" + summary + "\r\n"
                + "BEGIN:VALARM\r\n"
                + "ACTION:DISPLAY\r\n"
                + "TRIGGER:PT0M\r\n"
                + "DESCRIPTION:" + summary + "\r\n"
                + "END:VALARM\r\n"
                + "END:VEVENT\r\n"
                + "END:VCALENDAR\r\n";
    }

    @Scheduled(fixedDelayString = "${app.reminder.poll-interval}")
    public void fireDue() {
        LocalDateTime now = LocalDateTime.now(ZONE);
        List<Reminder> due = reminderMapper.selectList(new LambdaQueryWrapper<Reminder>()
                .eq(Reminder::getStatus, Reminder.PENDING).le(Reminder::getRemindAt, now)
                .orderByAsc(Reminder::getRemindAt).last("LIMIT 100"));
        for (Reminder r : due) {
            int n = reminderMapper.update(new LambdaUpdateWrapper<Reminder>()
                    .eq(Reminder::getId, r.getId()).eq(Reminder::getStatus, Reminder.PENDING)
                    .set(Reminder::getStatus, Reminder.SENT).set(Reminder::getSentAt, now));
            if (n == 1) {
                r.setStatus(Reminder.SENT);
                r.setSentAt(now);
                ReminderVO vo = ReminderVO.from(r);
                int online = notificationHub.push("reminder", vo);
                int webhooks = webhookNotifier.dispatchReminder(vo);
                log.info("提醒 {} 已到期并推送（在线客户端 {} 个，Webhook {} 个）：{}", r.getId(), online, webhooks, r.getContent());
            }
        }
    }
}

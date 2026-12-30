package com.meetingagent.reminder;

import com.meetingagent.common.Result;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 *   GET    /api/reminders?status=      提醒列表
 *   DELETE /api/reminders/{id}         取消（只能取消未发送的）
 *   GET    /api/notifications          订阅提醒推送（SSE）
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class ReminderController {

    private final ReminderService reminderService;
    private final NotificationHub notificationHub;
    private final WebhookNotifier webhookNotifier;

    public record ReminderCreateRequest(String content, String remindAt, Long todoId) {
    }

    public record WebhookCreateRequest(String name, String provider, String url, String secret) {
    }

    public record WebhookUpdateRequest(String name, String provider, String url, String secret, Boolean enabled) {
    }

    @GetMapping("/reminders")
    public Result<List<ReminderService.ReminderVO>> list(@RequestParam(required = false) String status) {
        return Result.ok(reminderService.list(status));
    }

    @PostMapping("/reminders")
    @ResponseStatus(HttpStatus.CREATED)
    public Result<ReminderService.ReminderVO> create(@RequestBody ReminderCreateRequest req) {
        return Result.ok(reminderService.create(req.content(), req.remindAt(), req.todoId(), null));
    }

    @DeleteMapping("/reminders/{id}")
    public Result<Void> cancel(@PathVariable Long id) {
        reminderService.cancel(id);
        return Result.ok(null);
    }

    @GetMapping("/reminders/{id}/ics")
    public ResponseEntity<byte[]> exportIcs(@PathVariable Long id) {
        String ics = reminderService.exportIcs(id);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_TYPE, "text/calendar; charset=UTF-8")
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename("reminder-" + id + ".ics", StandardCharsets.UTF_8).build().toString())
                .body(ics.getBytes(StandardCharsets.UTF_8));
    }

    @GetMapping("/webhooks")
    public Result<List<WebhookNotifier.ChannelVO>> listWebhooks() {
        return Result.ok(webhookNotifier.list());
    }

    @PostMapping("/webhooks")
    @ResponseStatus(HttpStatus.CREATED)
    public Result<WebhookNotifier.ChannelVO> createWebhook(@RequestBody WebhookCreateRequest req) {
        return Result.ok(webhookNotifier.create(req.name(), req.provider(), req.url(), req.secret()));
    }

    @PatchMapping("/webhooks/{id}")
    public Result<WebhookNotifier.ChannelVO> updateWebhook(@PathVariable Long id,
                                                           @RequestBody WebhookUpdateRequest req) {
        return Result.ok(webhookNotifier.update(id, req.name(), req.provider(), req.url(), req.secret(), req.enabled()));
    }

    @DeleteMapping("/webhooks/{id}")
    public Result<Void> deleteWebhook(@PathVariable Long id) {
        webhookNotifier.delete(id);
        return Result.ok(null);
    }

    @PostMapping("/webhooks/{id}/test")
    public Result<Void> testWebhook(@PathVariable Long id) {
        webhookNotifier.testChannel(id);
        return Result.ok(null);
    }

    @GetMapping("/notifications")
    public SseEmitter notifications() {
        return notificationHub.subscribe();
    }
}

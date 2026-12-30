package com.meetingagent.reminder;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * 通知推送（SSE）：前端打开页面时订阅 GET /api/notifications，提醒到期时推过去。
 *
 * 局限：订阅连接保存在本机内存里，部署多台时提醒可能由 A 机器触发、用户却连在 B 机器上。
 * 那时可以用 Redis 发布订阅（Pub/Sub）广播给所有机器，每台再推给自己的连接。
 */
@Slf4j
@Component
public class NotificationHub {

    private final Set<SseEmitter> emitters = new CopyOnWriteArraySet<>();

    public SseEmitter subscribe() {
        SseEmitter emitter = new SseEmitter(Duration.ofHours(1).toMillis());
        emitters.add(emitter);
        emitter.onCompletion(() -> emitters.remove(emitter));
        emitter.onTimeout(() -> emitters.remove(emitter));
        emitter.onError(e -> emitters.remove(emitter));
        try {
            emitter.send(SseEmitter.event().name("ready").data("已连接"));
        } catch (IOException e) {
            emitters.remove(emitter);
        }
        return emitter;
    }

    /** @return 成功推送的连接数 */
    public int push(String event, Object data) {
        int ok = 0;
        for (SseEmitter e : emitters) {
            try {
                e.send(SseEmitter.event().name(event).data(data));
                ok++;
            } catch (IOException | IllegalStateException ex) {
                emitters.remove(e);
            }
        }
        return ok;
    }
}

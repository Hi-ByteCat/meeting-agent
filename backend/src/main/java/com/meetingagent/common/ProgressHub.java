package com.meetingagent.common;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * 把会议处理进度通过 SSE 推给前端。
 *
 * SseEmitter 和第 1 步对话接口用的 Flux 有什么区别（面试可以对比着讲）：
 *   - Flux：数据源本身是流（大模型逐字返回），Controller 直接把流返回给前端
 *   - SseEmitter：数据来自别的线程（转写、纪要的后台线程），Controller 先把 emitter 交给前端，
 *     后台线程什么时候有消息就什么时候调用 emitter.send() 推送
 *
 * 局限：emitter 保存在本机内存里，只适合单实例部署。多实例时，前端连到 A 机器，任务却在 B 机器上跑，
 * 消息推不过去，需要借助 Redis 发布/订阅把事件广播到所有实例。
 */
@Slf4j
@Component
public class ProgressHub {

    private static final long TIMEOUT_MS = 30 * 60 * 1000L;

    /** 一场会议可能有多个页面同时在看，所以是 Set；读多写少，用 CopyOnWriteArraySet */
    private final Map<Long, Set<SseEmitter>> emitters = new ConcurrentHashMap<>();

    public SseEmitter subscribe(Long meetingId, String currentStatus) {
        SseEmitter emitter = new SseEmitter(TIMEOUT_MS);
        Set<SseEmitter> set = emitters.computeIfAbsent(meetingId, k -> new CopyOnWriteArraySet<>());
        set.add(emitter);
        Runnable remove = () -> set.remove(emitter);
        emitter.onCompletion(remove);
        emitter.onTimeout(remove);
        emitter.onError(e -> remove.run());
        // 一连上就先推一次当前状态，前端不用再单独查
        send(emitter, MeetingProgressEvent.of(meetingId, currentStatus, "当前状态"));
        return emitter;
    }

    @EventListener
    public void onProgress(MeetingProgressEvent event) {
        Set<SseEmitter> set = emitters.get(event.meetingId());
        if (set == null) {
            return;
        }
        for (SseEmitter emitter : set) {
            if (send(emitter, event) && event.terminal()) {
                emitter.complete();
            }
        }
        if (event.terminal()) {
            emitters.remove(event.meetingId());
        }
    }

    private boolean send(SseEmitter emitter, MeetingProgressEvent event) {
        try {
            emitter.send(SseEmitter.event().name("progress").data(Map.of(
                    "stage", event.stage(),
                    "message", event.message() == null ? "" : event.message(),
                    "terminal", event.terminal(),
                    "time", LocalDateTime.now().toString())));
            return true;
        } catch (IOException | IllegalStateException e) {
            // 前端已经关掉页面：移除即可，不影响后台任务
            log.debug("推送进度失败（客户端可能已断开）：{}", e.getMessage());
            emitter.completeWithError(e);
            return false;
        }
    }
}

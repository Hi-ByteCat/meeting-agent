package com.meetingagent.agent;

import com.meetingagent.common.BizException;
import com.meetingagent.common.Result;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.Message;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Agent 接口
 *   POST   /api/agent/chat                      一次性返回：回答 + 工具调用轨迹 + token
 *   GET    /api/agent/chat/stream?message=&conversationId=
 *          SSE：tool_start / tool_end（实时）→ answer → done
 *   GET    /api/agent/conversations/{id}        对话历史
 *   DELETE /api/agent/conversations/{id}        清空对话
 */
@Slf4j
@RestController
@RequestMapping("/api/agent")
public class AgentController {

    private final AgentService agentService;
    private final PendingActionService pendingActionService;
    private final TaskExecutor executor;

    public AgentController(AgentService agentService, PendingActionService pendingActionService,
                           @Qualifier("agentExecutor") TaskExecutor executor) {
        this.agentService = agentService;
        this.pendingActionService = pendingActionService;
        this.executor = executor;
    }

    /** conversationId 不传则开启新对话，返回值里带上新的 id，后续追问时传回来 */
    public record ChatRequest(@Size(max = 64) String conversationId,
                              @NotBlank @Size(max = 2000) String message,
                              Boolean requireApproval) {
    }

    public record HistoryItem(String role, String text) {
    }

    @PostMapping("/chat")
    public Result<AgentService.Reply> chat(@Valid @RequestBody ChatRequest req) {
        return Result.ok(agentService.chat(req.conversationId(), req.message().trim(),
                Boolean.TRUE.equals(req.requireApproval()), AgentService.Listener.NONE));
    }

    /** POST 流式 SSE：避免 GET URL 长度限制与 EventSource 断线自动重连导致重复写操作 */
    @PostMapping("/chat/stream")
    public SseEmitter streamPost(@Valid @RequestBody ChatRequest req) {
        return doStream(req.conversationId(), req.message().trim(), Boolean.TRUE.equals(req.requireApproval()));
    }

    @GetMapping("/chat/stream")
    public SseEmitter stream(@RequestParam @NotBlank @Size(max = 1000) String message,
                             @RequestParam(required = false) String conversationId,
                             @RequestParam(defaultValue = "false") boolean requireApproval) {
        return doStream(conversationId, message.trim(), requireApproval);
    }

    private SseEmitter doStream(String conversationId, String message, boolean requireApproval) {
        // 先校验 id，格式不对直接返回 400 JSON，而不是建立 SSE 连接之后再报错
        String cid = AgentService.normalizeConversationId(conversationId);
        SseEmitter emitter = new SseEmitter(Duration.ofMinutes(3).toMillis());
        AgentService.Listener listener = new AgentService.Listener() {
            @Override
            public void onToolStart(int round, String tool, String arguments) {
                send(emitter, "tool_start", Map.of("round", round, "tool", tool, "arguments", arguments));
            }

            @Override
            public void onToolEnd(AgentService.Step step) {
                send(emitter, "tool_end", step);
            }

            @Override
            public void onPendingAction(PendingActionService.ActionVO action) {
                send(emitter, "pending_action", action);
            }
        };
        try {
            executor.execute(() -> {
                try {
                    send(emitter, "answer", agentService.chat(cid, message, requireApproval, listener));
                } catch (BizException e) {
                    send(emitter, "error", Map.of("status", e.getStatus().value(), "message", e.getMessage()));
                } catch (Exception e) {
                    log.error("Agent 流式请求失败", e);
                    send(emitter, "error", Map.of("status", 500, "message", "服务异常，请稍后重试"));
                }
                send(emitter, "done", "[DONE]");
                emitter.complete();
            });
        } catch (TaskRejectedException e) {
            throw new BizException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "当前请求太多，请稍后再试");
        }
        return emitter;
    }

    @GetMapping("/conversations")
    public Result<List<AgentService.ConversationVO>> conversations() {
        return Result.ok(agentService.listConversations());
    }

    @GetMapping("/conversations/{id}/actions")
    public Result<List<PendingActionService.ActionVO>> actions(@PathVariable String id) {
        return Result.ok(pendingActionService.listByConversation(AgentService.normalizeConversationId(id)));
    }

    @PostMapping("/actions/{id}/approve")
    public Result<PendingActionService.ActionVO> approveAction(@PathVariable Long id) {
        return Result.ok(pendingActionService.approve(id));
    }

    @PostMapping("/actions/{id}/reject")
    public Result<PendingActionService.ActionVO> rejectAction(@PathVariable Long id) {
        return Result.ok(pendingActionService.reject(id));
    }

    @GetMapping("/conversations/{id}")
    public Result<List<HistoryItem>> history(@PathVariable String id) {
        List<Message> messages = agentService.history(id);
        return Result.ok(messages.stream().map(m -> new HistoryItem(m.getMessageType().getValue(), m.getText())).toList());
    }

    @DeleteMapping("/conversations/{id}")
    public Result<Void> clear(@PathVariable String id) {
        agentService.clear(id);
        return Result.ok(null);
    }

    /** 客户端断开后发送会失败，忽略即可（Agent 仍会跑完并写入记忆） */
    private static void send(SseEmitter emitter, String event, Object data) {
        try {
            emitter.send(SseEmitter.event().name(event).data(data));
        } catch (IOException | IllegalStateException e) {
            log.debug("SSE 客户端已断开：{}", e.getMessage());
        }
    }
}

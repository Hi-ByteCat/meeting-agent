package com.meetingagent.chat;

import com.meetingagent.common.Result;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Flux;

/**
 * 第 1 步：最基础的对话接口，验证"Java 后端 → 大模型"这条链路是通的。
 *
 * 两种调用方式（面试会问区别）：
 *   1. 同步：等大模型全部生成完再一次性返回。实现简单，但用户要干等好几秒。
 *   2. 流式（SSE）：大模型每生成一小段就推给前端，像打字机一样出现，体验好得多。
 *      SSE = Server-Sent Events，基于 HTTP 长连接的单向推送；和 WebSocket 相比更轻量，
 *      ChatGPT 网页版用的就是这种方式。
 */
@RestController
@RequestMapping("/api/chat")
@RequiredArgsConstructor  // Lombok：为 final 字段生成构造器，Spring 通过构造器注入 ChatClient
public class ChatController {

    private final ChatClient chatClient;

    public record ChatRequest(@NotBlank(message = "不能为空") String message) {
    }

    /** 同步调用：POST /api/chat  body: {"message":"你好"} */
    @PostMapping
    public Result<String> chat(@Valid @RequestBody ChatRequest req) {
        String answer = chatClient.prompt()
                .user(req.message())
                .call()
                .content();
        return Result.ok(answer);
    }

    /** 流式调用：GET /api/chat/stream?message=你好 */
    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<String>> stream(@RequestParam @NotBlank String message) {
        return chatClient.prompt()
                .user(message)
                .stream()
                .content()
                // 每一小段文字包装成一个 SSE 事件推给前端
                .map(chunk -> ServerSentEvent.builder(chunk).build())
                // 出错时也通过 SSE 告诉前端，而不是直接断开连接
                .onErrorResume(e -> Flux.just(
                        ServerSentEvent.<String>builder("[错误] " + e.getMessage()).event("error").build()))
                // 结束标记，前端收到后关闭连接
                .concatWith(Flux.just(ServerSentEvent.<String>builder("[DONE]").event("done").build()));
    }
}

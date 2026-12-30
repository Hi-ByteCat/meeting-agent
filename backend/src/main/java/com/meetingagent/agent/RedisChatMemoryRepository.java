package com.meetingagent.agent;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * 把多轮对话记忆存进 Redis。Spring AI 1.0 自带的只有内存、JDBC 等实现，这里自己实现 ChatMemoryRepository 接口。
 *
 * 设计取舍（面试常问）：
 *   - 为什么用 Redis 不用内存：服务重启不丢、多台机器共享同一份对话
 *   - 为什么不用 MySQL：对话记忆读写频繁、允许过期，Redis 更合适；设置 TTL，7 天没动静自动删除，不用写清理任务
 *   - 只存用户问题和最终回答，不存中间的工具调用和工具结果：工具结果（纪要、检索片段）动辄几千字，
 *     存下来每轮都要重复发给模型，token 成本很高；最终回答里已经包含了关键结论，追问时够用
 *   - 一个对话存成一个 JSON 字符串而不是 Redis List：MessageWindowChatMemory 每次都是整体读、整体写（截断到最近 N 条），
 *     整存整取最简单
 */
@Component
public class RedisChatMemoryRepository implements ChatMemoryRepository {

    static final String PREFIX = "agent:memory:";

    record StoredMessage(String role, String text) {
    }

    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;
    private final Duration ttl;

    public RedisChatMemoryRepository(StringRedisTemplate redis, ObjectMapper objectMapper,
                                     @Value("${app.agent.memory-ttl}") Duration ttl) {
        this.redis = redis;
        this.objectMapper = objectMapper;
        this.ttl = ttl;
    }

    /** 用 SCAN 分批遍历，不用 KEYS：KEYS 会一次扫描全部 key，数据量大时阻塞 Redis（单线程） */
    @Override
    public List<String> findConversationIds() {
        List<String> ids = new ArrayList<>();
        try (Cursor<String> c = redis.scan(ScanOptions.scanOptions().match(PREFIX + "*").count(200).build())) {
            c.forEachRemaining(k -> ids.add(k.substring(PREFIX.length())));
        }
        return ids;
    }

    @Override
    public List<Message> findByConversationId(String conversationId) {
        String json = redis.opsForValue().get(PREFIX + conversationId);
        if (json == null) {
            return List.of();
        }
        try {
            List<StoredMessage> stored = objectMapper.readValue(json, new TypeReference<>() {
            });
            return stored.stream().map(RedisChatMemoryRepository::toMessage).toList();
        } catch (JsonProcessingException e) {
            // 数据损坏时当作新对话，不影响使用
            return List.of();
        }
    }

    @Override
    public void saveAll(String conversationId, List<Message> messages) {
        List<StoredMessage> stored = messages.stream()
                .filter(m -> m.getMessageType() == MessageType.USER || m.getMessageType() == MessageType.ASSISTANT)
                .filter(m -> StringUtils.hasText(m.getText()))
                .map(m -> new StoredMessage(m.getMessageType().getValue(), m.getText()))
                .toList();
        try {
            // 每次写入都重置过期时间：只要对话还在继续，就不会过期
            redis.opsForValue().set(PREFIX + conversationId, objectMapper.writeValueAsString(stored), ttl);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void deleteByConversationId(String conversationId) {
        redis.delete(PREFIX + conversationId);
    }

    private static Message toMessage(StoredMessage m) {
        return switch (m.role()) {
            case "assistant" -> new AssistantMessage(m.text());
            case "system" -> new SystemMessage(m.text());
            default -> new UserMessage(m.text());
        };
    }
}

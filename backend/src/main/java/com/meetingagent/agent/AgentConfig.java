package com.meetingagent.agent;

import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class AgentConfig {

    /** 滑动窗口记忆：只保留最近 N 条消息，对话再长也不会让 token 无限增长 */
    @Bean
    public ChatMemory chatMemory(RedisChatMemoryRepository repository,
                                 @Value("${app.agent.memory-messages}") int maxMessages) {
        return MessageWindowChatMemory.builder().chatMemoryRepository(repository).maxMessages(maxMessages).build();
    }

    /**
     * MCP Server 会自动收集 ToolCallbackProvider 类型的 Bean 并对外开放。
     * 这里只放只读的 MeetingQueryTools；ActionTools（写操作）不对外。
     */
    @Bean
    public ToolCallbackProvider mcpTools(MeetingQueryTools queryTools) {
        return MethodToolCallbackProvider.builder().toolObjects(queryTools).build();
    }
}

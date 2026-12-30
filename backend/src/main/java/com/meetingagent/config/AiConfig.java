package com.meetingagent.config;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 大模型相关配置。
 *
 * ChatClient 是 Spring AI 提供的"对话客户端"，用链式 API 发请求：
 *   chatClient.prompt().user("你好").call().content()
 * 底层的 ChatModel（连哪个模型、用哪个 Key）由 application.yml 自动装配，
 * 这里只在它外面包一层默认行为，比如统一的系统提示词。
 */
@Configuration
public class AiConfig {

    static final String SYSTEM_PROMPT = """
            你是"会议助手"，帮助用户整理和理解会议内容。
            要求：回答简洁、条理清晰；不确定的内容要明确说不确定，不要编造。
            """;

    @Bean
    public ChatClient chatClient(ChatClient.Builder builder) {
        return builder
                .defaultSystem(SYSTEM_PROMPT)
                .build();
    }
}

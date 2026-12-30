package com.meetingagent.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * 转写任务专用线程池。
 *
 * 线程池参数是面试高频题：
 *   - 核心线程数 = 最大线程数 = 2：转写受 GPU 限制，多开线程没用，反而抢显存
 *   - 有界队列（100）：队列无界的话，任务堆积会把内存撑爆
 *   - 队列满了直接拒绝（AbortPolicy）：调用方捕获异常，把会议标成失败，提示用户稍后重试
 *
 * 为什么不用 @Async 默认线程池？转写这种慢任务应该和其他异步任务隔离开（"线程池隔离"），
 * 否则转写排满了，别的异步任务也跟着卡住。
 */
@Configuration
public class AsyncConfig {

    @Bean
    public ThreadPoolTaskExecutor asrExecutor(@Value("${app.asr.concurrency}") int concurrency,
                                              @Value("${app.asr.queue-capacity}") int queueCapacity) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(concurrency);
        executor.setMaxPoolSize(concurrency);
        executor.setQueueCapacity(queueCapacity);
        executor.setThreadNamePrefix("asr-");  // 日志里能看出是哪个线程池的线程
        executor.initialize();
        return executor;
    }

    /**
     * 纪要任务线程池。纪要主要在等大模型 API（IO 密集），可以比转写多开几个线程；
     * 真正同时请求大模型的数量由 MinutesGenerator 里的信号量统一限制。
     */
    @Bean
    public ThreadPoolTaskExecutor summaryExecutor(@Value("${app.summary.concurrency}") int concurrency) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(concurrency);
        executor.setMaxPoolSize(concurrency);
        executor.setQueueCapacity(100);
        executor.setThreadNamePrefix("summary-");
        executor.initialize();
        return executor;
    }

    /** Agent 流式请求：每个请求要串行调用多轮大模型和工具，耗时十几秒，不能占用 Tomcat 的请求线程 */
    @Bean
    public ThreadPoolTaskExecutor agentExecutor(@Value("${app.agent.concurrency}") int concurrency) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(concurrency);
        executor.setMaxPoolSize(concurrency);
        executor.setQueueCapacity(50);
        executor.setThreadNamePrefix("agent-");
        executor.initialize();
        return executor;
    }

    /** 建 RAG 索引：单线程即可（向量化服务本身串行），也保证同一场会议的"删旧写新"不会并发交错 */
    @Bean
    public ThreadPoolTaskExecutor indexExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setQueueCapacity(1000);
        executor.setThreadNamePrefix("index-");
        executor.initialize();
        return executor;
    }
}

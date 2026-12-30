package com.meetingagent.agent;

import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.execution.ToolExecutionException;
import org.springframework.ai.tool.metadata.ToolMetadata;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * 写操作预算（装饰器）：同一次请求里所有写工具共用一个计数器，超过上限后不再执行，
 * 而是返回错误信息给模型，让它向用户说明并请求确认。用户确认后在下一条消息里继续，预算重新计算。
 */
class WriteBudgetToolCallback implements ToolCallback {

    private final ToolCallback delegate;
    private final AtomicInteger used;
    private final int max;

    WriteBudgetToolCallback(ToolCallback delegate, AtomicInteger used, int max) {
        this.delegate = delegate;
        this.used = used;
        this.max = max;
    }

    @Override
    public ToolDefinition getToolDefinition() {
        return delegate.getToolDefinition();
    }

    @Override
    public ToolMetadata getToolMetadata() {
        return delegate.getToolMetadata();
    }

    @Override
    public String call(String input) {
        return call(input, null);
    }

    @Override
    public String call(String input, ToolContext context) {
        if (used.incrementAndGet() > max) {
            throw new ToolExecutionException(getToolDefinition(), new IllegalStateException(
                    "本次请求的写操作已达上限（" + max + " 次），这次没有执行。请把已完成的和还没执行的操作告诉用户，"
                            + "请用户确认后再继续。"));
        }
        return context == null ? delegate.call(input) : delegate.call(input, context);
    }
}

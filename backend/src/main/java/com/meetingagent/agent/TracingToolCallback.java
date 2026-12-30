package com.meetingagent.agent;

import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.execution.ToolExecutionException;
import org.springframework.ai.tool.metadata.ToolMetadata;

import java.util.function.IntSupplier;

/**
 * 给工具调用"套一层"（装饰器模式）：记录每次调用的参数、结果、耗时、是否出错，用于
 *   1. 接口返回调用轨迹（前端展示"Agent 做了哪些事"，也方便调试）
 *   2. 流式接口实时推送"正在调用 xxx"
 * 工具本身的代码完全不用改。
 */
class TracingToolCallback implements ToolCallback {

    /** 结果只保留前面一段用于展示，完整结果照常交给模型 */
    private static final int PREVIEW = 600;

    interface Listener {
        void onStart(int round, String tool, String arguments);

        void onEnd(AgentService.Step step);
    }

    private final ToolCallback delegate;
    private final IntSupplier round;
    private final Listener listener;

    TracingToolCallback(ToolCallback delegate, IntSupplier round, Listener listener) {
        this.delegate = delegate;
        this.round = round;
        this.listener = listener;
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
        String name = getToolDefinition().name();
        int r = round.getAsInt();
        listener.onStart(r, name, input);
        long start = System.currentTimeMillis();
        try {
            String result = context == null ? delegate.call(input) : delegate.call(input, context);
            listener.onEnd(new AgentService.Step(r, name, input, preview(result), System.currentTimeMillis() - start, false));
            return result;
        } catch (RuntimeException e) {
            String msg = rootMessage(e);
            listener.onEnd(new AgentService.Step(r, name, input, "错误：" + msg, System.currentTimeMillis() - start, true));
            // 统一包装成 ToolExecutionException：Spring AI 会把错误信息作为工具结果交给模型，
            // 模型看到"会议不存在""时间必须晚于当前时间"之类的提示，可以自己改正参数重试，而不是整个请求失败
            throw e instanceof ToolExecutionException te ? te
                    : new ToolExecutionException(getToolDefinition(), new IllegalArgumentException(msg, e));
        }
    }

    static String rootMessage(Throwable e) {
        Throwable t = e;
        while (t.getCause() != null && t.getCause() != t) {
            t = t.getCause();
        }
        return t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
    }

    private static String preview(String s) {
        return s == null || s.length() <= PREVIEW ? s : s.substring(0, PREVIEW) + "…（共 " + s.length() + " 字）";
    }
}

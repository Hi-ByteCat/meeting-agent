package com.meetingagent.agent;

import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;

import java.util.function.Consumer;

/**
 * 写操作审批拦截装饰器（Human-in-the-loop）：
 * 开启审批模式时，不直接执行写操作，而是创建 PENDING 审批单并通知前端展示审批卡片，
 * 同时告知模型“已提交待用户确认”，避免越权或批量误改。
 */
class ApprovalToolCallback implements ToolCallback {

    private final ToolCallback delegate;
    private final String conversationId;
    private final PendingActionService pendingActionService;
    private final Consumer<PendingActionService.ActionVO> onCreated;

    ApprovalToolCallback(ToolCallback delegate,
                         String conversationId,
                         PendingActionService pendingActionService,
                         Consumer<PendingActionService.ActionVO> onCreated) {
        this.delegate = delegate;
        this.conversationId = conversationId;
        this.pendingActionService = pendingActionService;
        this.onCreated = onCreated;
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
        String toolName = getToolDefinition().name();
        PendingActionService.ActionVO action = pendingActionService.createPending(conversationId, toolName, input);
        if (onCreated != null) {
            onCreated.accept(action);
        }
        return "【等待用户确认】已生成审批卡片 #" + action.id() + "（" + action.summary()
                + "）。该写操作尚未真正执行，请简明告知用户在界面卡片上点击「确认执行」或「拒绝」。";
    }
}

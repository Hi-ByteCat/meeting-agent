package com.meetingagent.agent;

import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class AgentApprovalTest {

    @Test
    void approvalCallbackInterceptsWriteToolWithoutCallingDelegate() {
        ToolCallback delegate = mock(ToolCallback.class);
        when(delegate.getToolDefinition()).thenReturn(ToolDefinition.builder()
                .name("update_todo_status").description("update").inputSchema("{}").build());
        when(delegate.getToolMetadata()).thenReturn(ToolMetadata.builder().build());

        PendingActionService pendingService = mock(PendingActionService.class);
        var created = new PendingActionService.ActionVO(
                42L, "conv-1", "update_todo_status", "{\"todoId\":5,\"status\":\"DONE\"}",
                "将待办 #5 状态修改为 DONE", AgentPendingAction.PENDING, null, LocalDateTime.now(), null);
        when(pendingService.createPending("conv-1", "update_todo_status", "{\"todoId\":5,\"status\":\"DONE\"}"))
                .thenReturn(created);

        List<PendingActionService.ActionVO> notified = new ArrayList<>();
        ApprovalToolCallback cb = new ApprovalToolCallback(delegate, "conv-1", pendingService, notified::add);
        String result = cb.call("{\"todoId\":5,\"status\":\"DONE\"}");

        verify(delegate, never()).call(anyString());
        verify(delegate, never()).call(anyString(), any());
        assertThat(notified).containsExactly(created);
        assertThat(result).contains("等待用户确认", "#42");
    }

    @Test
    void summarizeProducesReadablePreview() {
        assertThat(PendingActionService.summarize("create_todo",
                "{\"task\":\"整理接口文档\",\"owner\":\"张三\",\"due\":\"周五\"}")).contains("整理接口文档", "张三", "周五");
        assertThat(PendingActionService.summarize("update_todo_status",
                "{\"todoId\":9,\"status\":\"DONE\"}")).isEqualTo("将待办 #9 状态修改为 DONE");
        assertThat(PendingActionService.summarize("create_reminder",
                "{\"content\":\"评审会\",\"remindAt\":\"2026-12-31 09:00\"}")).contains("2026-12-31 09:00", "评审会");
    }
}

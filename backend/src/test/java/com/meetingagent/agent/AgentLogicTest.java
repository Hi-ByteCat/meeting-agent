package com.meetingagent.agent;

import com.meetingagent.common.BizException;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.execution.ToolExecutionException;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AgentLogicTest {

    static class DemoTools {
        @Tool(name = "add", description = "两数相加")
        public int add(@ToolParam(description = "a") int a, @ToolParam(description = "b") int b) {
            return a + b;
        }

        @Tool(name = "find_meeting", description = "查会议")
        public String find(@ToolParam(description = "id") Long id) {
            throw BizException.notFound("会议不存在：" + id);
        }
    }

    private static ToolCallback tool(String name, List<AgentService.Step> steps, List<String> started) {
        ToolCallback raw = Arrays.stream(MethodToolCallbackProvider.builder().toolObjects(new DemoTools()).build()
                .getToolCallbacks()).filter(t -> t.getToolDefinition().name().equals(name)).findFirst().orElseThrow();
        return new TracingToolCallback(raw, () -> 2, new TracingToolCallback.Listener() {
            @Override
            public void onStart(int round, String tool, String arguments) {
                started.add(round + ":" + tool);
            }

            @Override
            public void onEnd(AgentService.Step step) {
                steps.add(step);
            }
        });
    }

    @Test
    void tracingRecordsSuccessfulCall() {
        List<AgentService.Step> steps = new ArrayList<>();
        List<String> started = new ArrayList<>();
        String result = tool("add", steps, started).call("{\"a\":2,\"b\":3}");

        assertThat(result).isEqualTo("5");
        assertThat(started).containsExactly("2:add");
        assertThat(steps).hasSize(1);
        assertThat(steps.get(0).error()).isFalse();
        assertThat(steps.get(0).round()).isEqualTo(2);
        assertThat(steps.get(0).arguments()).contains("\"a\":2");
    }

    @Test
    void toolErrorIsRecordedAndRethrownForModel() {
        List<AgentService.Step> steps = new ArrayList<>();
        ToolCallback t = tool("find_meeting", steps, new ArrayList<>());

        // 抛出 ToolExecutionException：Spring AI 会把错误信息作为工具结果交给模型，而不是让整个请求失败
        assertThatThrownBy(() -> t.call("{\"id\":99}"))
                .isInstanceOf(ToolExecutionException.class)
                .hasMessageContaining("会议不存在：99");
        assertThat(steps).singleElement().satisfies(s -> {
            assertThat(s.error()).isTrue();
            assertThat(s.result()).isEqualTo("错误：会议不存在：99");
        });
    }

    @Test
    void writeBudgetBlocksCallsBeyondLimit() {
        ToolCallback raw = Arrays.stream(MethodToolCallbackProvider.builder().toolObjects(new DemoTools()).build()
                .getToolCallbacks()).filter(t -> t.getToolDefinition().name().equals("add")).findFirst().orElseThrow();
        java.util.concurrent.atomic.AtomicInteger used = new java.util.concurrent.atomic.AtomicInteger();
        ToolCallback guarded = new WriteBudgetToolCallback(raw, used, 2);

        assertThat(guarded.call("{\"a\":1,\"b\":1}")).isEqualTo("2");
        assertThat(guarded.call("{\"a\":1,\"b\":2}")).isEqualTo("3");
        assertThatThrownBy(() -> guarded.call("{\"a\":1,\"b\":3}"))
                .isInstanceOf(ToolExecutionException.class).hasMessageContaining("已达上限");
    }

    @Test
    void toolSchemaMarksOptionalParams() {
        ToolCallback[] cbs = MethodToolCallbackProvider.builder()
                .toolObjects(new MeetingQueryTools(null, null, null, null)).build().getToolCallbacks();
        ToolCallback search = Arrays.stream(cbs)
                .filter(c -> c.getToolDefinition().name().equals("search_meeting_content")).findFirst().orElseThrow();
        String schema = search.getToolDefinition().inputSchema();
        // query 必填、meetingId 可选：模型看 schema 决定传哪些参数
        assertThat(schema).contains("\"required\"").contains("query");
        assertThat(schema.substring(schema.indexOf("\"required\""))).doesNotContain("meetingId");
        assertThat(cbs).extracting(c -> c.getToolDefinition().name())
                .containsExactlyInAnyOrder("list_meetings", "get_meeting_summary", "search_meeting_content", "list_todos");
    }

    @Test
    void conversationIdValidation() {
        assertThat(AgentService.normalizeConversationId(null)).hasSize(36);
        assertThat(AgentService.normalizeConversationId("abc-123_X")).isEqualTo("abc-123_X");
        assertThatThrownBy(() -> AgentService.normalizeConversationId("../etc"))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> AgentService.normalizeConversationId("a".repeat(65)))
                .isInstanceOf(BizException.class);
    }

    @Test
    void systemPromptContainsTodayForRelativeTime() {
        assertThat(AgentService.systemPrompt()).contains(LocalDate.now(com.meetingagent.reminder.ReminderService.ZONE).toString());
        assertThat(MeetingQueryTools.formatTime(65_000)).isEqualTo("01:05");
        assertThat(MeetingQueryTools.formatTime(3_725_000)).isEqualTo("1:02:05");
    }
}

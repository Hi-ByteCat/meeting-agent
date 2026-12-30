package com.meetingagent.agent;

import com.meetingagent.reminder.ReminderService;
import com.meetingagent.todo.TodoService;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

/**
 * 写操作工具：新建待办、改待办状态、设置提醒。只给本系统的 Agent 用，不通过 MCP 对外开放。
 *
 * 安全措施：
 *   1. 不提供删除工具（删除只能用户在界面上操作）
 *   2. 描述里写明"只有用户明确要求才调用"，系统提示词里还要求信息不全时先问用户
 *   3. 参数校验在业务层（TodoService / ReminderService），模型传了错误参数会收到错误信息，可以自己改正后重试
 */
@Component
@RequiredArgsConstructor
public class ActionTools {

    /** ToolContext 里放当前对话 id 的 key：由 AgentService 传入，不暴露给模型 */
    static final String CONVERSATION_ID = "conversationId";

    private final TodoService todoService;
    private final ReminderService reminderService;

    @Tool(name = "create_todo", description = """
            新建一条待办。只有用户明确要求新建 / 添加待办时才调用。
            关联会议时先用 list_meetings 查到会议 id。""")
    public TodoService.TodoVO createTodo(
            @ToolParam(description = "要做的事，简洁具体") String task,
            @ToolParam(description = "负责人；用户没说时不传", required = false) String owner,
            @ToolParam(description = "截止时间，照用户原话，如\"周五前\"；没说时不传", required = false) String due,
            @ToolParam(description = "关联的会议 id；不关联时不传", required = false) Long meetingId) {
        return todoService.create(task, owner, due, meetingId);
    }

    @Tool(name = "update_todo_status", description = """
            把待办标记为已完成（DONE）或重新打开（OPEN）。只有用户明确要求时才调用。
            不知道待办 id 时先用 list_todos 查。""")
    public TodoService.TodoVO updateTodoStatus(
            @ToolParam(description = "待办 id") Long todoId,
            @ToolParam(description = "DONE 或 OPEN") String status) {
        return todoService.updateStatus(todoId, status);
    }

    @Tool(name = "create_reminder", description = """
            在指定时间提醒用户。只有用户明确要求提醒、并且给出了时间时才调用；用户没说时间就先问，不要自己定。
            时间要根据系统提示中的"当前时间"换算成绝对时间，格式 yyyy-MM-dd HH:mm，必须晚于当前时间。""")
    public ReminderService.ReminderVO createReminder(
            @ToolParam(description = "提醒内容") String content,
            @ToolParam(description = "提醒时间，格式 yyyy-MM-dd HH:mm（北京时间）") String remindAt,
            @ToolParam(description = "关联的待办 id；不关联时不传", required = false) Long todoId,
            ToolContext context) {
        Object cid = context == null ? null : context.getContext().get(CONVERSATION_ID);
        return reminderService.create(content, remindAt, todoId, cid == null ? null : cid.toString());
    }
}

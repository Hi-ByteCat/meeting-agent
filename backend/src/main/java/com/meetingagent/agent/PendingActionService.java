package com.meetingagent.agent;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.meetingagent.common.BizException;
import com.meetingagent.reminder.ReminderService;
import com.meetingagent.todo.TodoService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Agent 写操作结构化审批服务（Human-in-the-loop）：
 * 写操作先落库为 PENDING 审批单并返回预览卡片，用户点击「确认执行」后才真正调用业务服务落库。
 */
@Service
@RequiredArgsConstructor
public class PendingActionService {

    private final AgentPendingActionMapper mapper;
    private final TodoService todoService;
    private final ReminderService reminderService;
    private final ObjectMapper objectMapper;

    public record ActionVO(Long id, String conversationId, String toolName, String argumentsJson,
                           String summary, String status, String resultText,
                           LocalDateTime createdAt, LocalDateTime resolvedAt) {
        static ActionVO from(AgentPendingAction a) {
            return new ActionVO(a.getId(), a.getConversationId(), a.getToolName(), a.getArgumentsJson(),
                    a.getSummary(), a.getStatus(), a.getResultText(), a.getCreatedAt(), a.getResolvedAt());
        }
    }

    public ActionVO createPending(String conversationId, String toolName, String argumentsJson) {
        AgentPendingAction a = new AgentPendingAction();
        a.setConversationId(conversationId);
        a.setToolName(toolName);
        a.setArgumentsJson(argumentsJson == null ? "{}" : argumentsJson);
        a.setSummary(summarize(toolName, argumentsJson));
        a.setStatus(AgentPendingAction.PENDING);
        mapper.insert(a);
        return ActionVO.from(mapper.selectById(a.getId()));
    }

    public List<ActionVO> listByConversation(String conversationId) {
        return mapper.selectList(new LambdaQueryWrapper<AgentPendingAction>()
                        .eq(AgentPendingAction::getConversationId, conversationId)
                        .orderByDesc(AgentPendingAction::getId)
                        .last("LIMIT 50"))
                .stream().map(ActionVO::from).toList();
    }

    /** 原子抢占 PENDING 状态后执行对应写操作 */
    public ActionVO approve(Long actionId) {
        AgentPendingAction action = mapper.selectById(actionId);
        if (action == null) {
            throw BizException.notFound("审批记录不存在：" + actionId);
        }
        if (!AgentPendingAction.PENDING.equals(action.getStatus())) {
            throw BizException.conflict("该操作已处理，当前状态：" + action.getStatus());
        }
        try {
            String result = executeTool(action);
            LocalDateTime now = LocalDateTime.now();
            int n = mapper.update(new LambdaUpdateWrapper<AgentPendingAction>()
                    .eq(AgentPendingAction::getId, actionId)
                    .eq(AgentPendingAction::getStatus, AgentPendingAction.PENDING)
                    .set(AgentPendingAction::getStatus, AgentPendingAction.APPROVED)
                    .set(AgentPendingAction::getResultText, result)
                    .set(AgentPendingAction::getResolvedAt, now));
            if (n == 0) {
                throw BizException.conflict("该操作已被并发处理");
            }
            return ActionVO.from(mapper.selectById(actionId));
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            mapper.update(new LambdaUpdateWrapper<AgentPendingAction>()
                    .eq(AgentPendingAction::getId, actionId)
                    .eq(AgentPendingAction::getStatus, AgentPendingAction.PENDING)
                    .set(AgentPendingAction::getStatus, AgentPendingAction.FAILED)
                    .set(AgentPendingAction::getResultText, e.getMessage())
                    .set(AgentPendingAction::getResolvedAt, LocalDateTime.now()));
            throw BizException.badRequest("执行操作失败：" + e.getMessage());
        }
    }

    public ActionVO reject(Long actionId) {
        int n = mapper.update(new LambdaUpdateWrapper<AgentPendingAction>()
                .eq(AgentPendingAction::getId, actionId)
                .eq(AgentPendingAction::getStatus, AgentPendingAction.PENDING)
                .set(AgentPendingAction::getStatus, AgentPendingAction.REJECTED)
                .set(AgentPendingAction::getResultText, "用户已拒绝执行")
                .set(AgentPendingAction::getResolvedAt, LocalDateTime.now()));
        if (n == 0) {
            throw BizException.conflict("审批记录不存在或已处理：" + actionId);
        }
        return ActionVO.from(mapper.selectById(actionId));
    }

    public void deleteByConversation(String conversationId) {
        mapper.delete(new LambdaQueryWrapper<AgentPendingAction>()
                .eq(AgentPendingAction::getConversationId, conversationId));
    }

    private String executeTool(AgentPendingAction action) throws Exception {
        JsonNode args = objectMapper.readTree(action.getArgumentsJson());
        return switch (action.getToolName()) {
            case "create_todo" -> {
                TodoService.TodoVO vo = todoService.create(
                        text(args, "task"),
                        text(args, "owner"),
                        text(args, "due"),
                        longVal(args, "meetingId"));
                yield "已创建待办 #" + vo.id() + "：" + vo.task();
            }
            case "update_todo_status" -> {
                Long todoId = longVal(args, "todoId");
                String status = text(args, "status");
                TodoService.TodoVO vo = todoService.updateStatus(todoId, status);
                yield "已将待办 #" + vo.id() + " 更新为 " + vo.status();
            }
            case "create_reminder" -> {
                ReminderService.ReminderVO vo = reminderService.create(
                        text(args, "content"),
                        text(args, "remindAt"),
                        longVal(args, "todoId"),
                        action.getConversationId());
                yield "已创建提醒 #" + vo.id() + "（" + vo.remindAt() + "）：" + vo.content();
            }
            default -> throw new IllegalArgumentException("不支持的审批工具：" + action.getToolName());
        };
    }

    static String summarize(String toolName, String argumentsJson) {
        try {
            JsonNode args = new ObjectMapper().readTree(argumentsJson == null ? "{}" : argumentsJson);
            return switch (toolName) {
                case "create_todo" -> {
                    String task = text(args, "task");
                    String owner = text(args, "owner");
                    String due = text(args, "due");
                    StringBuilder sb = new StringBuilder("新建待办「").append(task == null ? "" : task).append("」");
                    if (StringUtils.hasText(owner)) sb.append(" · 负责人：").append(owner);
                    if (StringUtils.hasText(due)) sb.append(" · 截止：").append(due);
                    yield sb.toString();
                }
                case "update_todo_status" -> "将待办 #" + longVal(args, "todoId") + " 状态修改为 " + text(args, "status");
                case "create_reminder" -> "设置提醒（" + text(args, "remindAt") + "）：" + text(args, "content");
                default -> "执行操作 " + toolName;
            };
        } catch (Exception e) {
            return "执行操作 " + toolName;
        }
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n.get(field);
        return v == null || v.isNull() ? null : v.asText();
    }

    private static Long longVal(JsonNode n, String field) {
        JsonNode v = n.get(field);
        if (v == null || v.isNull()) {
            return null;
        }
        return v.isNumber() ? v.asLong() : Long.valueOf(v.asText());
    }
}

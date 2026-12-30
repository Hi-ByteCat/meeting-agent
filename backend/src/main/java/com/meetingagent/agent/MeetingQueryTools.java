package com.meetingagent.agent;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.meetingagent.meeting.Meeting;
import com.meetingagent.meeting.MeetingMapper;
import com.meetingagent.meeting.MeetingService;
import com.meetingagent.meeting.MeetingStatus;
import com.meetingagent.meeting.MeetingVO;
import com.meetingagent.rag.RagChatService;
import com.meetingagent.rag.RagSearchService.MetadataFilter;
import com.meetingagent.summary.SummaryService;
import com.meetingagent.summary.SummaryVO;
import com.meetingagent.todo.TodoService;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;

/**
 * 只读工具：查会议、查纪要、检索原文、查待办。
 * 除了给本系统的 Agent 用，也通过 MCP 开放给外部 AI 客户端——只开放只读工具，写操作不对外（最小权限）。
 *
 * 工具描述写给大模型看，决定了它会不会选对工具（面试常问"模型怎么知道该调哪个工具"）：
 * 写清楚"做什么、适合什么问题、什么时候不该用"，比写"怎么实现"重要得多。
 * 返回值会被序列化成 JSON 交给模型，所以只放模型需要的字段，省 token。
 */
@Component
public class MeetingQueryTools {

    private final MeetingMapper meetingMapper;
    private final SummaryService summaryService;
    private final RagChatService ragChatService;
    private final TodoService todoService;

    /**
     * 踩坑：Spring AI 的 ToolCallingManager 启动时会收集所有 ToolCallbackProvider（包括给 MCP 用的那个），
     * 而这里依赖的纪要、RAG 服务又依赖大模型客户端 → ToolCallingManager，形成循环依赖，启动失败。
     * 用 @Lazy 注入代理对象，第一次调用工具时才去取真正的 Bean，打破循环。
     */
    public MeetingQueryTools(MeetingMapper meetingMapper, @Lazy SummaryService summaryService,
                             @Lazy RagChatService ragChatService, TodoService todoService) {
        this.meetingMapper = meetingMapper;
        this.summaryService = summaryService;
        this.ragChatService = ragChatService;
        this.todoService = todoService;
    }

    public record MeetingBrief(Long id, String title, MeetingStatus status, Integer durationMinutes,
                               String meetingDate, String project, List<String> tags, String createdAt) {
    }

    public record TopicBrief(String title, String summary, List<String> conclusions) {
    }

    public record TodoBrief(Long id, String task, String owner, String due, String status) {
    }

    public record MinutesBrief(Long meetingId, String title, String overview, List<TopicBrief> topics,
                               List<TodoBrief> todos) {
    }

    public record Fragment(int index, Long meetingId, String meetingTitle, String time, String type,
                           String text, double relevance) {
    }

    @Tool(name = "list_meetings", description = """
            列出会议（按开会日期与时间倒序，最多 20 场），可按标题关键词、所属项目、标签、日期范围过滤。
            返回会议 id、标题、状态、时长（分钟）、开会日期、项目、标签、创建时间。
            其他工具需要会议 id 时，先用它查到 id；不要猜 id。""")
    public List<MeetingBrief> listMeetings(
            @ToolParam(description = "标题关键词；不需要过滤时不传", required = false) String keyword,
            @ToolParam(description = "所属项目名；不过滤时不传", required = false) String project,
            @ToolParam(description = "标签名；不过滤时不传", required = false) String tag,
            @ToolParam(description = "开始日期 yyyy-MM-dd；不过滤时不传", required = false) String fromDate,
            @ToolParam(description = "结束日期 yyyy-MM-dd；不过滤时不传", required = false) String toDate) {
        return meetingMapper.selectList(MeetingService.buildFilterQuery(
                                keyword, project, tag, parseDate(fromDate), parseDate(toDate))
                        .orderByDesc(Meeting::getMeetingDate)
                        .orderByDesc(Meeting::getId).last("LIMIT 20"))
                .stream().map(m -> new MeetingBrief(m.getId(), m.getTitle(), m.getStatus(),
                        m.getDurationSec() == null ? null : Math.round(m.getDurationSec() / 60f),
                        m.getMeetingDate() == null ? null : m.getMeetingDate().toString(),
                        m.getProject(), MeetingVO.parseTags(m.getTags()),
                        m.getCreatedAt() == null ? null : m.getCreatedAt().toLocalDate().toString()))
                .toList();
    }

    @Tool(name = "get_meeting_summary", description = """
            获取一场会议的纪要：概述、议题（要点和结论）、待办（含待办 id）。
            适合概括性问题：会议讨论了什么、有哪些结论、整体情况、对比多场会议。
            细节问题（具体数字、某人原话）用 search_meeting_content。""")
    public MinutesBrief getMeetingSummary(@ToolParam(description = "会议 id") Long meetingId) {
        Meeting m = meetingMapper.selectById(meetingId);
        if (m == null) {
            throw new IllegalArgumentException("会议不存在：" + meetingId + "，请先用 list_meetings 查询");
        }
        SummaryVO s = summaryService.get(meetingId);
        return new MinutesBrief(meetingId, m.getTitle(), s.overview(),
                s.topics().stream().map(t -> new TopicBrief(t.title(), t.summary(), t.conclusions())).toList(),
                s.todos().stream().map(t -> new TodoBrief(t.id(), t.task(), t.owner(), t.due(), t.status())).toList());
    }

    @Tool(name = "search_meeting_content", description = """
            在会议转写原文和纪要中检索与问题相关的片段（混合检索 + 重排序），返回片段原文、所属会议、时间、相关度。
            适合细节问题：具体数字、谁说了什么、某件事是怎么定的。返回空列表表示会议里没有相关内容。
            可按会议 id、所属项目、标签、日期范围限定检索范围；都不传则在所有会议中检索。""")
    public List<Fragment> searchMeetingContent(
            @ToolParam(description = "检索语句：完整的问题或关键词，例如\"赠品成本控制在多少\"") String query,
            @ToolParam(description = "限定在某场会议；不限定时不传", required = false) Long meetingId,
            @ToolParam(description = "限定在某个项目；不限定时不传", required = false) String project,
            @ToolParam(description = "限定在某个标签；不限定时不传", required = false) String tag,
            @ToolParam(description = "开始日期 yyyy-MM-dd；不限定时不传", required = false) String fromDate,
            @ToolParam(description = "结束日期 yyyy-MM-dd；不限定时不传", required = false) String toDate) {
        MetadataFilter filter = new MetadataFilter(project, tag, parseDate(fromDate), parseDate(toDate));
        return ragChatService.retrieve(query, meetingId, filter).stream()
                .map(c -> new Fragment(c.index(), c.meetingId(), c.meetingTitle(), formatTime(c.startMs()),
                        switch (c.kind()) {
                            case "TOPIC" -> "纪要议题";
                            case "TODO" -> "纪要待办";
                            case "KEYFRAME" -> "屏幕画面";
                            default -> "转写原文";
                        }, c.text(), Math.round(c.score() * 1000) / 1000.0))
                .toList();
    }

    private static LocalDate parseDate(String s) {
        if (!StringUtils.hasText(s)) {
            return null;
        }
        try {
            return LocalDate.parse(s.trim());
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("日期格式应为 yyyy-MM-dd，收到：" + s);
        }
    }

    @Tool(name = "list_todos", description = """
            查询待办事项，可按负责人、状态、会议过滤，返回待办 id、内容、负责人、截止时间、状态、所属会议。
            负责人可能是名字（如"小王"）或"说话人N"，模糊匹配。""")
    public List<TodoService.TodoVO> listTodos(
            @ToolParam(description = "负责人；不过滤时不传", required = false) String owner,
            @ToolParam(description = "状态：OPEN（未完成）或 DONE（已完成）；不过滤时不传", required = false) String status,
            @ToolParam(description = "会议 id；不过滤时不传", required = false) Long meetingId) {
        return todoService.list(owner, status, meetingId);
    }

    static String formatTime(Integer ms) {
        if (ms == null) {
            return null;
        }
        int sec = ms / 1000;
        return sec >= 3600 ? String.format("%d:%02d:%02d", sec / 3600, sec / 60 % 60, sec % 60)
                : String.format("%02d:%02d", sec / 60, sec % 60);
    }
}

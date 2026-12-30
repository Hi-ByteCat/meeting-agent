package com.meetingagent.summary;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.meetingagent.meeting.Meeting;
import com.meetingagent.meeting.MeetingMapper;
import com.meetingagent.meeting.MeetingStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.stream.Collectors;

/**
 * 纪要的持久化。和 TranscriptService 一样，事务方法单独放一个类，避免自调用导致事务失效。
 */
@Service
@RequiredArgsConstructor
public class SummaryStore {

    private final MeetingSummaryMapper summaryMapper;
    private final TodoItemMapper todoMapper;
    private final MeetingMapper meetingMapper;
    private final ObjectMapper objectMapper;

    /** 纪要、待办、会议状态在一个事务里更新：重新生成时旧纪要和旧待办整体替换 */
    public void save(Long meetingId, MinutesGenerator.Result r, long elapsedMs) {
        save(meetingId, r, elapsedMs, "default");
    }

    @Transactional
    public void save(Long meetingId, MinutesGenerator.Result r, long elapsedMs, String templateCode) {
        summaryMapper.delete(new LambdaQueryWrapper<MeetingSummary>().eq(MeetingSummary::getMeetingId, meetingId));
        // 只删纪要提取的待办；Agent / 用户手动新建的关联到这场会议的待办要保留
        todoMapper.delete(new LambdaQueryWrapper<TodoItem>().eq(TodoItem::getMeetingId, meetingId)
                .eq(TodoItem::getSource, TodoItem.SOURCE_SUMMARY));

        MeetingSummary s = new MeetingSummary();
        s.setMeetingId(meetingId);
        s.setContent(toJson(new MeetingMinutes(r.minutes().overview(), r.minutes().topics(), List.of())));
        s.setModel(r.model());
        s.setTemplateCode(templateCode == null || templateCode.isBlank() ? "default" : templateCode);
        s.setChunkCount(r.chunks());
        s.setPromptTokens((int) r.promptTokens());
        s.setCompletionTokens((int) r.completionTokens());
        s.setElapsedMs((int) elapsedMs);
        s.setInvalidRefs(r.invalidRefs());
        summaryMapper.insert(s);

        List<TodoItem> todos = r.minutes().todos().stream().map(t -> {
            TodoItem item = new TodoItem();
            item.setMeetingId(meetingId);
            item.setTask(truncate(t.task(), 500));
            item.setOwner(truncate(t.owner(), 100));
            item.setDueText(truncate(t.due(), 100));
            item.setRefs(t.refs().stream().map(String::valueOf).collect(Collectors.joining(",")));
            item.setStatus(TodoItem.OPEN);
            item.setSource(TodoItem.SOURCE_SUMMARY);
            return item;
        }).toList();
        if (!todos.isEmpty()) {
            todoMapper.insert(todos);
        }

        int updated = meetingMapper.update(new LambdaUpdateWrapper<Meeting>()
                .eq(Meeting::getId, meetingId)
                .eq(Meeting::getStatus, MeetingStatus.SUMMARIZING)
                .set(Meeting::getStatus, MeetingStatus.DONE)
                .set(Meeting::getErrorMsg, null));
        if (updated == 0) {
            throw new IllegalStateException("会议状态已变化（可能已被删除），放弃保存纪要");
        }
    }

    private String toJson(Object o) {
        try {
            return objectMapper.writeValueAsString(o);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String truncate(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}

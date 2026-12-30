package com.meetingagent.todo;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.meetingagent.common.BizException;
import com.meetingagent.common.MeetingProgressEvent;
import com.meetingagent.meeting.Meeting;
import com.meetingagent.meeting.MeetingMapper;
import com.meetingagent.meeting.MeetingStatus;
import com.meetingagent.speaker.SpeakerService;
import com.meetingagent.summary.SummaryVO;
import com.meetingagent.summary.TodoItem;
import com.meetingagent.summary.TodoItemMapper;
import com.meetingagent.transcript.TranscriptSegment;
import com.meetingagent.transcript.TranscriptSegmentMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** 待办的查询和修改。REST 接口和 Agent 工具都走这里，校验逻辑只写一份 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TodoService {

    private static final Set<String> STATUSES = Set.of(TodoItem.OPEN, TodoItem.DONE);

    private final TodoItemMapper todoMapper;
    private final MeetingMapper meetingMapper;
    private final TranscriptSegmentMapper segmentMapper;
    private final SpeakerService speakerService;
    private final ApplicationEventPublisher events;

    public record TodoVO(Long id, Long meetingId, String meetingTitle, String task, String owner, String due,
                         String status, String source, LocalDateTime createdAt, List<SummaryVO.RefVO> refs) {
    }

    /** owner 模糊匹配（"说话人1"、"小王"）；status 为空表示全部 */
    public List<TodoVO> list(String owner, String status, Long meetingId) {
        String st = normalizeStatus(status, true);
        List<TodoItem> items = todoMapper.selectList(new LambdaQueryWrapper<TodoItem>()
                .like(StringUtils.hasText(owner), TodoItem::getOwner, owner == null ? null : owner.trim())
                .eq(st != null, TodoItem::getStatus, st)
                .eq(meetingId != null, TodoItem::getMeetingId, meetingId)
                .orderByDesc(TodoItem::getId)
                .last("LIMIT 100"));
        return toVO(items);
    }

    public TodoVO create(String task, String owner, String due, Long meetingId) {
        if (!StringUtils.hasText(task) || task.length() > 500) {
            throw BizException.badRequest("待办内容不能为空，且不超过 500 字");
        }
        if (meetingId != null && meetingMapper.selectById(meetingId) == null) {
            throw BizException.notFound("会议不存在：" + meetingId);
        }
        TodoItem t = new TodoItem();
        t.setMeetingId(meetingId);
        t.setTask(task.trim());
        t.setOwner(blankToNull(owner, 100));
        t.setDueText(blankToNull(due, 100));
        t.setStatus(TodoItem.OPEN);
        t.setSource(TodoItem.SOURCE_AGENT);
        todoMapper.insert(t);
        return get(t.getId());
    }

    public TodoVO updateStatus(Long id, String status) {
        return update(id, status, null, null, null);
    }

    /** 支持单独改状态，也支持同时编辑事项内容、负责人、截止时间 */
    public TodoVO update(Long id, String status, String task, String owner, String due) {
        TodoItem existing = todoMapper.selectById(id);
        if (existing == null) {
            throw BizException.notFound("待办不存在：" + id);
        }
        LambdaUpdateWrapper<TodoItem> uw = new LambdaUpdateWrapper<TodoItem>().eq(TodoItem::getId, id);
        boolean changed = false;
        if (status != null) {
            uw.set(TodoItem::getStatus, normalizeStatus(status, false));
            changed = true;
        }
        if (task != null) {
            if (!StringUtils.hasText(task) || task.trim().length() > 500) {
                throw BizException.badRequest("待办内容不能为空，且不超过 500 字");
            }
            uw.set(TodoItem::getTask, task.trim());
            changed = true;
        }
        if (owner != null) {
            uw.set(TodoItem::getOwner, blankToNull(owner, 100));
            changed = true;
        }
        if (due != null) {
            uw.set(TodoItem::getDueText, blankToNull(due, 100));
            changed = true;
        }
        if (!changed) {
            throw BizException.badRequest("未提供需要修改的字段");
        }
        todoMapper.update(uw);
        if (existing.getMeetingId() != null) {
            Meeting m = meetingMapper.selectById(existing.getMeetingId());
            if (m != null && m.getStatus() == MeetingStatus.DONE) {
                events.publishEvent(MeetingProgressEvent.of(m.getId(), "REINDEX", "待办更新，重建索引"));
            }
        }
        return get(id);
    }

    /**
     * 会议删除后：纪要提取的待办一起删掉；用户 / Agent 手动建的待办保留，只解除和会议的关联。
     * 之前（第 4 步）删会议不删待办，第 6 步 Agent 能查询待办后，会查到已删除会议的待办，所以补上
     */
    @EventListener(condition = "#event.stage == 'DELETED'")
    public void onMeetingDeleted(MeetingProgressEvent event) {
        int removed = todoMapper.delete(new LambdaQueryWrapper<TodoItem>()
                .eq(TodoItem::getMeetingId, event.meetingId()).eq(TodoItem::getSource, TodoItem.SOURCE_SUMMARY));
        int unlinked = todoMapper.update(new LambdaUpdateWrapper<TodoItem>()
                .eq(TodoItem::getMeetingId, event.meetingId()).set(TodoItem::getMeetingId, null));
        log.info("会议 {} 已删除：删除纪要待办 {} 条，解除关联手动待办 {} 条", event.meetingId(), removed, unlinked);
    }

    public void delete(Long id) {
        if (todoMapper.deleteById(id) == 0) {
            throw BizException.notFound("待办不存在：" + id);
        }
    }

    public TodoVO get(Long id) {
        TodoItem t = todoMapper.selectById(id);
        if (t == null) {
            throw BizException.notFound("待办不存在：" + id);
        }
        return toVO(List.of(t)).get(0);
    }

    /** 批量查会议标题、发言人姓名与原话出处，避免 N+1 查询 */
    private List<TodoVO> toVO(List<TodoItem> items) {
        if (items.isEmpty()) {
            return List.of();
        }
        Set<Long> ids = items.stream().map(TodoItem::getMeetingId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, String> titles = ids.isEmpty() ? Map.of() : meetingMapper.selectBatchIds(ids).stream()
                .collect(Collectors.toMap(Meeting::getId, Meeting::getTitle));
        Map<Long, Map<Integer, String>> speakerNames = ids.isEmpty() ? Map.of() : speakerService.nameMaps(ids);

        // 收集每场会议需要展示的出处句号
        Map<Long, Set<Integer>> neededSeqs = new HashMap<>();
        for (TodoItem t : items) {
            if (t.getMeetingId() == null || !StringUtils.hasText(t.getRefs())) {
                continue;
            }
            for (int seq : parseRefs(t.getRefs())) {
                neededSeqs.computeIfAbsent(t.getMeetingId(), k -> new LinkedHashSet<>()).add(seq);
            }
        }
        Map<Long, Map<Integer, TranscriptSegment>> segByMeeting = new HashMap<>();
        for (Map.Entry<Long, Set<Integer>> e : neededSeqs.entrySet()) {
            List<TranscriptSegment> segs = segmentMapper.selectList(new LambdaQueryWrapper<TranscriptSegment>()
                    .eq(TranscriptSegment::getMeetingId, e.getKey())
                    .in(TranscriptSegment::getSeq, e.getValue()));
            segByMeeting.put(e.getKey(), segs.stream()
                    .collect(Collectors.toMap(TranscriptSegment::getSeq, s -> s, (a, b) -> a)));
        }

        return items.stream().map(t -> {
            Long mid = t.getMeetingId();
            List<SummaryVO.RefVO> refList = resolveRefs(mid, t.getRefs(),
                    mid == null ? Map.of() : segByMeeting.getOrDefault(mid, Map.of()),
                    mid == null ? Map.of() : speakerNames.getOrDefault(mid, Map.of()));
            return new TodoVO(t.getId(), mid, mid == null ? null : titles.get(mid),
                    t.getTask(), t.getOwner(), t.getDueText(), t.getStatus(), t.getSource(), t.getCreatedAt(), refList);
        }).toList();
    }

    private static List<Integer> parseRefs(String raw) {
        if (!StringUtils.hasText(raw)) {
            return List.of();
        }
        List<Integer> out = new ArrayList<>();
        for (String part : raw.split(",")) {
            try {
                out.add(Integer.parseInt(part.trim()));
            } catch (NumberFormatException ignored) {
                // 跳过非法值
            }
        }
        return out;
    }

    private static List<SummaryVO.RefVO> resolveRefs(Long meetingId, String rawRefs,
                                                     Map<Integer, TranscriptSegment> segMap,
                                                     Map<Integer, String> names) {
        if (meetingId == null || !StringUtils.hasText(rawRefs) || segMap.isEmpty()) {
            return List.of();
        }
        List<SummaryVO.RefVO> out = new ArrayList<>();
        for (int seq : parseRefs(rawRefs)) {
            TranscriptSegment s = segMap.get(seq);
            if (s != null) {
                String name = s.getSpeaker() == null ? null : names.get(s.getSpeaker());
                out.add(new SummaryVO.RefVO(s.getSeq(), s.getStartMs(), s.getSpeaker(), name, s.getText()));
            }
        }
        return out;
    }

    private static String normalizeStatus(String status, boolean allowEmpty) {
        if (!StringUtils.hasText(status)) {
            if (allowEmpty) {
                return null;
            }
            throw BizException.badRequest("状态不能为空，可选 OPEN / DONE");
        }
        String st = status.trim().toUpperCase();
        if (!STATUSES.contains(st)) {
            throw BizException.badRequest("状态只能是 OPEN 或 DONE，收到：" + status);
        }
        return st;
    }

    private static String blankToNull(String s, int max) {
        if (!StringUtils.hasText(s) || "null".equalsIgnoreCase(s.trim())) {
            return null;
        }
        s = s.trim();
        return s.length() <= max ? s : s.substring(0, max);
    }
}

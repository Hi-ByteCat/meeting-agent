package com.meetingagent.summary;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.meetingagent.common.BizException;
import com.meetingagent.common.MeetingProgressEvent;
import com.meetingagent.meeting.Meeting;
import com.meetingagent.meeting.MeetingMapper;
import com.meetingagent.meeting.MeetingStatus;
import com.meetingagent.speaker.SpeakerService;
import com.meetingagent.summary.SummaryVO.RefVO;
import com.meetingagent.transcript.TranscriptSegment;
import com.meetingagent.transcript.TranscriptSegmentMapper;
import com.meetingagent.vision.MeetingKeyframe;
import com.meetingagent.vision.VisionService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 纪要任务调度：和转写一样用"条件更新 + 专用线程池 + 启动恢复"，状态 SUMMARIZING → DONE / FAILED。
 */
@Slf4j
@Service
public class SummaryService {

    /** 允许（重新）生成纪要的状态；FAILED 时还要求已经有转写结果（转写失败的会议不能生成纪要） */
    private static final List<MeetingStatus> SUMMARIZABLE =
            List.of(MeetingStatus.TRANSCRIBED, MeetingStatus.DONE, MeetingStatus.FAILED);

    private final MeetingMapper meetingMapper;
    private final TranscriptSegmentMapper segmentMapper;
    private final MeetingSummaryMapper summaryMapper;
    private final TodoItemMapper todoMapper;
    private final SpeakerService speakerService;
    private final VisionService visionService;
    private final SummaryTemplateService templateService;
    private final MinutesGenerator generator;
    private final SummaryStore store;
    private final ApplicationEventPublisher events;
    private final ObjectMapper objectMapper;
    private final TaskExecutor executor;
    private final boolean auto;

    public SummaryService(MeetingMapper meetingMapper, TranscriptSegmentMapper segmentMapper,
                          MeetingSummaryMapper summaryMapper, TodoItemMapper todoMapper,
                          SpeakerService speakerService, VisionService visionService,
                          SummaryTemplateService templateService,
                          MinutesGenerator generator, SummaryStore store, ApplicationEventPublisher events,
                          ObjectMapper objectMapper, @Qualifier("summaryExecutor") TaskExecutor executor,
                          @Value("${app.summary.auto}") boolean auto) {
        this.meetingMapper = meetingMapper;
        this.segmentMapper = segmentMapper;
        this.summaryMapper = summaryMapper;
        this.todoMapper = todoMapper;
        this.speakerService = speakerService;
        this.visionService = visionService;
        this.templateService = templateService;
        this.generator = generator;
        this.store = store;
        this.events = events;
        this.objectMapper = objectMapper;
        this.executor = executor;
        this.auto = auto;
    }

    /** 转写完成后自动生成纪要（监听转写模块发出的事件，两个模块互不依赖） */
    @EventListener(condition = "#event.stage == 'TRANSCRIBED'")
    public void onTranscribed(MeetingProgressEvent event) {
        if (auto) {
            enqueue(event.meetingId());
        }
    }

    public boolean enqueue(Long meetingId) {
        return enqueue(meetingId, null);
    }

    public boolean enqueue(Long meetingId, String templateCode) {
        boolean hasTranscript = segmentMapper.exists(new LambdaQueryWrapper<TranscriptSegment>()
                .eq(TranscriptSegment::getMeetingId, meetingId));
        if (!hasTranscript) {
            return false;
        }
        String effectiveCode = StringUtils.hasText(templateCode) ? templateCode.trim() : "default";
        if (!"default".equals(effectiveCode) && templateService.findByCode(effectiveCode) == null) {
            throw BizException.badRequest("纪要模板不存在：" + effectiveCode);
        }
        int updated = meetingMapper.update(new LambdaUpdateWrapper<Meeting>()
                .eq(Meeting::getId, meetingId)
                .in(Meeting::getStatus, SUMMARIZABLE)
                .set(Meeting::getStatus, MeetingStatus.SUMMARIZING)
                .set(Meeting::getErrorMsg, null));
        if (updated == 0) {
            return false;
        }
        events.publishEvent(MeetingProgressEvent.of(meetingId, "SUMMARIZING", "开始生成纪要"));
        try {
            executor.execute(() -> process(meetingId, effectiveCode));
        } catch (TaskRejectedException e) {
            markFailed(meetingId, "纪要队列已满，请稍后重试");
        }
        return true;
    }

    void process(Long meetingId, String templateCode) {
        long start = System.currentTimeMillis();
        try {
            Meeting m = meetingMapper.selectById(meetingId);
            if (m == null) {
                return;
            }
            List<TranscriptSegment> segments = segmentMapper.selectList(new LambdaQueryWrapper<TranscriptSegment>()
                    .eq(TranscriptSegment::getMeetingId, meetingId)
                    .orderByAsc(TranscriptSegment::getSeq));
            Map<Integer, String> speakerNames = speakerService.nameMap(meetingId);
            String visualNotes = formatVisualNotes(visionService.listEntities(meetingId));
            SummaryTemplate tpl = templateService.findByCode(templateCode);
            String extraInstruction = tpl != null && !"default".equals(tpl.getCode()) ? tpl.getInstruction() : null;
            MinutesGenerator.Result r = generator.generate(m.getTitle(), segments, speakerNames, visualNotes,
                    extraInstruction, (stage, msg) -> events.publishEvent(MeetingProgressEvent.of(meetingId, stage, msg)));
            long elapsed = System.currentTimeMillis() - start;
            store.save(meetingId, r, elapsed, templateCode);
            log.info("会议 {} 纪要完成：{} 段，{} 个议题，{} 条待办，token {}+{}，无效引用 {}，耗时 {}ms",
                    meetingId, r.chunks(), r.minutes().topics().size(), r.minutes().todos().size(),
                    r.promptTokens(), r.completionTokens(), r.invalidRefs(), elapsed);
            events.publishEvent(MeetingProgressEvent.end(meetingId, "DONE", "纪要已生成"));
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.warn("会议 {} 纪要生成失败：{}", meetingId, e.toString());
            markFailed(meetingId, e.getMessage());
        }
    }

    private void markFailed(Long meetingId, String reason) {
        String msg = "纪要生成失败：" + (reason == null ? "未知错误" : reason);
        meetingMapper.update(new LambdaUpdateWrapper<Meeting>()
                .eq(Meeting::getId, meetingId)
                .eq(Meeting::getStatus, MeetingStatus.SUMMARIZING)
                .set(Meeting::getStatus, MeetingStatus.FAILED)
                .set(Meeting::getErrorMsg, msg.length() > 900 ? msg.substring(0, 900) + "…" : msg));
        events.publishEvent(MeetingProgressEvent.end(meetingId, "FAILED", msg));
    }

    /** 服务重启恢复：卡在 SUMMARIZING 的会议重新生成 */
    @EventListener(ApplicationReadyEvent.class)
    public void recoverUnfinished() {
        List<Meeting> stuck = meetingMapper.selectList(new LambdaQueryWrapper<Meeting>()
                .eq(Meeting::getStatus, MeetingStatus.SUMMARIZING));
        for (Meeting m : stuck) {
            meetingMapper.update(new LambdaUpdateWrapper<Meeting>()
                    .eq(Meeting::getId, m.getId())
                    .eq(Meeting::getStatus, MeetingStatus.SUMMARIZING)
                    .set(Meeting::getStatus, MeetingStatus.TRANSCRIBED));
            enqueue(m.getId());
        }
        if (!stuck.isEmpty()) {
            log.info("重新提交了 {} 个未完成的纪要任务", stuck.size());
        }
    }

    public SummaryVO get(Long meetingId) {
        MeetingSummary s = summaryMapper.selectOne(new LambdaQueryWrapper<MeetingSummary>()
                .eq(MeetingSummary::getMeetingId, meetingId));
        if (s == null) {
            throw BizException.notFound("纪要尚未生成");
        }
        MeetingMinutes content;
        try {
            content = objectMapper.readValue(s.getContent(), MeetingMinutes.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("纪要数据损坏", e);
        }
        List<TodoItem> todos = todoMapper.selectList(new LambdaQueryWrapper<TodoItem>()
                .eq(TodoItem::getMeetingId, meetingId).orderByAsc(TodoItem::getId));
        Map<Integer, TranscriptSegment> bySeq = segmentMapper.selectList(new LambdaQueryWrapper<TranscriptSegment>()
                        .eq(TranscriptSegment::getMeetingId, meetingId))
                .stream().collect(Collectors.toMap(TranscriptSegment::getSeq, Function.identity()));
        Map<Integer, String> speakerNames = speakerService.nameMap(meetingId);

        List<SummaryVO.TopicVO> topics = content.topics().stream()
                .map(t -> new SummaryVO.TopicVO(t.title(), t.summary(), t.conclusions(), refs(t.refs(), bySeq, speakerNames)))
                .toList();
        List<SummaryVO.TodoVO> todoVOs = todos.stream()
                .map(t -> new SummaryVO.TodoVO(t.getId(), t.getTask(), t.getOwner(), t.getDueText(), t.getStatus(),
                        refs(parseRefs(t.getRefs()), bySeq, speakerNames)))
                .toList();
        return new SummaryVO(meetingId, content.overview(), topics, todoVOs,
                new SummaryVO.Stats(s.getModel(), s.getTemplateCode(), s.getChunkCount(), s.getPromptTokens(),
                        s.getCompletionTokens(), s.getElapsedMs(), s.getInvalidRefs()),
                s.getUpdatedAt());
    }

    public SummaryVO update(Long meetingId, String overview, List<MeetingMinutes.Topic> topics) {
        MeetingSummary s = summaryMapper.selectOne(new LambdaQueryWrapper<MeetingSummary>()
                .eq(MeetingSummary::getMeetingId, meetingId));
        if (s == null) {
            throw BizException.notFound("纪要尚未生成");
        }
        if (!StringUtils.hasText(overview)) {
            throw BizException.badRequest("会议概述不能为空");
        }
        List<MeetingMinutes.Topic> cleanTopics = (topics == null ? List.<MeetingMinutes.Topic>of() : topics).stream()
                .filter(t -> t != null && StringUtils.hasText(t.title()))
                .map(t -> new MeetingMinutes.Topic(
                        t.title().trim(),
                        t.summary() == null ? "" : t.summary().trim(),
                        t.conclusions() == null ? List.of() : t.conclusions().stream()
                                .filter(StringUtils::hasText).map(String::trim).toList(),
                        t.refs() == null ? List.of() : t.refs()))
                .toList();
        try {
            String json = objectMapper.writeValueAsString(new MeetingMinutes(overview.trim(), cleanTopics, List.of()));
            summaryMapper.update(new LambdaUpdateWrapper<MeetingSummary>()
                    .eq(MeetingSummary::getId, s.getId())
                    .set(MeetingSummary::getContent, json));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("序列化纪要失败", e);
        }
        Meeting m = meetingMapper.selectById(meetingId);
        if (m != null && m.getStatus() == MeetingStatus.DONE) {
            events.publishEvent(MeetingProgressEvent.of(meetingId, "REINDEX", "人工编辑纪要，重建索引"));
        }
        return get(meetingId);
    }

    private static List<RefVO> refs(List<Integer> seqs, Map<Integer, TranscriptSegment> bySeq,
                                    Map<Integer, String> speakerNames) {
        return seqs.stream().map(bySeq::get).filter(java.util.Objects::nonNull)
                .map(seg -> new RefVO(seg.getSeq(), seg.getStartMs(), seg.getSpeaker(),
                        seg.getSpeaker() == null ? null : speakerNames.get(seg.getSpeaker()), seg.getText()))
                .toList();
    }

    private static String formatVisualNotes(List<MeetingKeyframe> keyframes) {
        if (keyframes == null || keyframes.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (MeetingKeyframe kf : keyframes) {
            if (!StringUtils.hasText(kf.getCaption())) {
                continue;
            }
            int sec = Math.max(0, kf.getTimestampMs() == null ? 0 : kf.getTimestampMs()) / 1000;
            sb.append(String.format("[%02d:%02d] %s\n", sec / 60, sec % 60, kf.getCaption().trim()));
        }
        return sb.isEmpty() ? null : sb.toString();
    }

    private static List<Integer> parseRefs(String refs) {
        if (!StringUtils.hasText(refs)) {
            return List.of();
        }
        return Arrays.stream(refs.split(",")).map(String::trim).map(Integer::valueOf).toList();
    }
}

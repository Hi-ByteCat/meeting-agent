package com.meetingagent.rag;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.Refresh;
import co.elastic.clients.elasticsearch.core.BulkRequest;
import co.elastic.clients.elasticsearch.core.BulkResponse;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.meetingagent.common.MeetingProgressEvent;
import com.meetingagent.meeting.Meeting;
import com.meetingagent.meeting.MeetingMapper;
import com.meetingagent.meeting.MeetingStatus;
import com.meetingagent.speaker.SpeakerService;
import com.meetingagent.summary.MeetingMinutes;
import com.meetingagent.summary.MeetingSummary;
import com.meetingagent.summary.MeetingSummaryMapper;
import com.meetingagent.summary.TodoItem;
import com.meetingagent.summary.TodoItemMapper;
import com.meetingagent.transcript.TranscriptSegment;
import com.meetingagent.transcript.TranscriptSegmentMapper;
import com.meetingagent.vision.MeetingKeyframe;
import com.meetingagent.vision.VisionService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * RAG 索引：会议 → 切块 → 向量化 → 写入 ES。
 *
 * 触发方式又是监听事件：纪要完成（DONE）后自动建索引，会议删除后删索引。
 * 第 4 步说"以后加新的后续步骤只要多一个监听器"，这里就是例子——转写和纪要模块一行代码都不用改。
 */
@Slf4j
@Service
public class RagIndexService {

    private final ElasticsearchClient es;
    private final EmbedClient embedClient;
    private final MeetingMapper meetingMapper;
    private final TranscriptSegmentMapper segmentMapper;
    private final MeetingSummaryMapper summaryMapper;
    private final TodoItemMapper todoMapper;
    private final SpeakerService speakerService;
    private final VisionService visionService;
    private final ObjectMapper objectMapper;
    private final TaskExecutor executor;
    private final String index;
    private final int chunkChars;
    private final int overlapChars;

    public RagIndexService(ElasticsearchClient es, EmbedClient embedClient, MeetingMapper meetingMapper,
                           TranscriptSegmentMapper segmentMapper, MeetingSummaryMapper summaryMapper,
                           TodoItemMapper todoMapper, SpeakerService speakerService, VisionService visionService,
                           ObjectMapper objectMapper,
                           @Qualifier("indexExecutor") TaskExecutor executor,
                           @Value("${app.rag.index}") String index,
                           @Value("${app.rag.chunk-chars}") int chunkChars,
                           @Value("${app.rag.overlap-chars}") int overlapChars) {
        this.es = es;
        this.embedClient = embedClient;
        this.meetingMapper = meetingMapper;
        this.segmentMapper = segmentMapper;
        this.summaryMapper = summaryMapper;
        this.todoMapper = todoMapper;
        this.speakerService = speakerService;
        this.visionService = visionService;
        this.objectMapper = objectMapper;
        this.executor = executor;
        this.index = index;
        this.chunkChars = chunkChars;
        this.overlapChars = overlapChars;
    }

    /** 启动时确保索引存在；ES 没启动也不影响服务启动，只记警告（检索功能暂时不可用） */
    @EventListener(ApplicationReadyEvent.class)
    public void init() {
        try {
            ensureIndex();
        } catch (Exception e) {
            log.warn("初始化 ES 索引失败（检索功能暂不可用）：{}", e.getMessage());
        }
    }

    @EventListener
    public void onProgress(MeetingProgressEvent event) {
        if ("DONE".equals(event.stage()) || "REINDEX".equals(event.stage())) {
            executor.execute(() -> safeIndex(event.meetingId()));
        } else if ("DELETED".equals(event.stage())) {
            executor.execute(() -> safeDelete(event.meetingId()));
        }
    }

    private void safeIndex(Long meetingId) {
        try {
            indexMeeting(meetingId);
        } catch (Exception e) {
            // 建索引失败不影响会议本身，可以通过 /api/rag/reindex 补建
            log.warn("会议 {} 建索引失败：{}", meetingId, e.toString());
        }
    }

    private void safeDelete(Long meetingId) {
        try {
            deleteMeeting(meetingId);
        } catch (Exception e) {
            log.warn("会议 {} 删除索引失败：{}", meetingId, e.toString());
        }
    }

    public void ensureIndex() throws IOException {
        if (es.indices().exists(e -> e.index(index)).value()) {
            return;
        }
        try (InputStream mapping = new ClassPathResource("es/meeting_chunks.json").getInputStream()) {
            es.indices().create(c -> c.index(index).withJson(mapping));
        }
        log.info("已创建 ES 索引 {}", index);
    }

    /**
     * 重建一场会议的索引：先删旧文档再写新的（幂等，重复调用结果一样）。
     * @return 写入的文档数
     */
    public int indexMeeting(Long meetingId) throws IOException {
        ensureIndex();
        Meeting m = meetingMapper.selectById(meetingId);
        if (m == null) {
            deleteMeeting(meetingId);
            return 0;
        }
        long start = System.currentTimeMillis();
        List<TranscriptSegment> segments = segmentMapper.selectList(new LambdaQueryWrapper<TranscriptSegment>()
                .eq(TranscriptSegment::getMeetingId, meetingId).orderByAsc(TranscriptSegment::getSeq));
        java.util.Map<Integer, String> speakerNames = speakerService.nameMap(meetingId);

        List<RagDocument> docs = new ArrayList<>(
                RagChunker.transcriptChunks(m.getTitle(), meetingId, segments, chunkChars, overlapChars, speakerNames));
        MeetingSummary summary = summaryMapper.selectOne(new LambdaQueryWrapper<MeetingSummary>()
                .eq(MeetingSummary::getMeetingId, meetingId));
        if (summary != null) {
            MeetingMinutes minutes = objectMapper.readValue(summary.getContent(), MeetingMinutes.class);
            List<TodoItem> todos = todoMapper.selectList(new LambdaQueryWrapper<TodoItem>()
                    .eq(TodoItem::getMeetingId, meetingId));
            docs.addAll(RagChunker.summaryChunks(m.getTitle(), meetingId, minutes, todos, segments));
        }
        List<MeetingKeyframe> keyframes = visionService.listEntities(meetingId);
        docs.addAll(RagChunker.keyframeChunks(m.getTitle(), meetingId, keyframes));

        List<List<Float>> vectors = embedClient.embedDocuments(docs.stream().map(RagDocument::contextualText).toList());

        deleteMeeting(meetingId);
        if (!docs.isEmpty()) {
            BulkRequest.Builder bulk = new BulkRequest.Builder().refresh(Refresh.WaitFor);
            for (int i = 0; i < docs.size(); i++) {
                RagDocument doc = docs.get(i).withVector(vectors.get(i));
                // 文档 ID 固定为"会议-类型-序号"：重建时覆盖而不是重复写入
                String id = meetingId + "-" + doc.kind() + "-" + i;
                bulk.operations(op -> op.index(idx -> idx.index(index).id(id).document(doc)));
            }
            BulkResponse resp = es.bulk(bulk.build());
            if (resp.errors()) {
                String reason = resp.items().stream().filter(it -> it.error() != null)
                        .map(it -> it.error().reason()).findFirst().orElse("未知");
                throw new IllegalStateException("写入 ES 失败：" + reason);
            }
        }
        log.info("会议 {} 已建索引：{} 个片段（原文 {}、纪要 {}），耗时 {}ms", meetingId, docs.size(),
                docs.stream().filter(d -> RagDocument.TRANSCRIPT.equals(d.kind())).count(),
                docs.stream().filter(d -> !RagDocument.TRANSCRIPT.equals(d.kind())).count(),
                System.currentTimeMillis() - start);
        return docs.size();
    }

    public void deleteMeeting(Long meetingId) throws IOException {
        es.deleteByQuery(d -> d.index(index).refresh(true)
                .query(q -> q.term(t -> t.field("meeting_id").value(meetingId))));
    }

    /** 给所有已完成的会议重建索引（第一次上线 RAG、或改了切块策略之后用） */
    public int reindexAll() throws IOException {
        List<Meeting> done = meetingMapper.selectList(new LambdaQueryWrapper<Meeting>()
                .eq(Meeting::getStatus, MeetingStatus.DONE));
        int total = 0;
        for (Meeting m : done) {
            total += indexMeeting(m.getId());
        }
        return total;
    }
}

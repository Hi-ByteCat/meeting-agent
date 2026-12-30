package com.meetingagent.rag;

import com.meetingagent.common.Result;
import com.meetingagent.rag.RagSearchService.MetadataFilter;
import com.meetingagent.rag.RagSearchService.Mode;
import com.meetingagent.rag.RagSearchService.SearchHit;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.time.LocalDate;
import java.util.List;

/**
 * 会议知识库接口
 *   POST /api/rag/ask              问答（一次性返回）
 *   GET  /api/rag/ask/stream       问答（SSE 流式）
 *   GET  /api/rag/search           只检索不生成（调试、评测用；mode 可选四种检索方式做对比）
 *   POST /api/rag/reindex          重建全部索引
 *   POST /api/rag/index/{id}       重建某场会议的索引
 */
@RestController
@RequestMapping("/api/rag")
@RequiredArgsConstructor
public class RagController {

    private final RagChatService chatService;
    private final RagSearchService searchService;
    private final RagIndexService indexService;

    /** meetingId 为空时在所有（或满足项目/标签/日期过滤的）会议里检索 */
    public record AskRequest(@NotBlank @Size(max = 500) String question, Long meetingId,
                             String project, String tag, LocalDate fromDate, LocalDate toDate) {
    }

    @PostMapping("/ask")
    public Result<RagChatService.Answer> ask(@Valid @RequestBody AskRequest req) {
        return Result.ok(chatService.ask(req.question().trim(), req.meetingId(),
                new MetadataFilter(req.project(), req.tag(), req.fromDate(), req.toDate())));
    }

    @PostMapping(value = "/ask/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<Object>> askStreamPost(@Valid @RequestBody AskRequest req) {
        return chatService.askStream(req.question().trim(), req.meetingId(),
                new MetadataFilter(req.project(), req.tag(), req.fromDate(), req.toDate()));
    }

    @GetMapping(value = "/ask/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<Object>> askStream(@RequestParam @NotBlank @Size(max = 500) String question,
                                                   @RequestParam(required = false) Long meetingId,
                                                   @RequestParam(required = false) String project,
                                                   @RequestParam(required = false) String tag,
                                                   @RequestParam(required = false) LocalDate fromDate,
                                                   @RequestParam(required = false) LocalDate toDate) {
        return chatService.askStream(question.trim(), meetingId, new MetadataFilter(project, tag, fromDate, toDate));
    }

    @GetMapping("/search")
    public Result<List<SearchHit>> search(@RequestParam @NotBlank String q,
                                          @RequestParam(required = false) Long meetingId,
                                          @RequestParam(required = false) String project,
                                          @RequestParam(required = false) String tag,
                                          @RequestParam(required = false) LocalDate fromDate,
                                          @RequestParam(required = false) LocalDate toDate,
                                          @RequestParam(defaultValue = "HYBRID_RERANK") Mode mode,
                                          @RequestParam(defaultValue = "5") @Min(1) @Max(50) int k) {
        return Result.ok(searchService.search(q.trim(), meetingId,
                new MetadataFilter(project, tag, fromDate, toDate), mode, k));
    }

    @PostMapping("/reindex")
    public Result<Integer> reindex() throws IOException {
        return Result.ok(indexService.reindexAll());
    }

    @PostMapping("/index/{meetingId}")
    public Result<Integer> index(@PathVariable Long meetingId) throws IOException {
        return Result.ok(indexService.indexMeeting(meetingId));
    }
}

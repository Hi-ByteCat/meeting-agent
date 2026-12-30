package com.meetingagent.meeting;

import com.meetingagent.common.PageResult;
import com.meetingagent.common.Result;
import com.meetingagent.summary.SummaryVO;
import com.meetingagent.transcript.CorrectionVO;
import com.meetingagent.transcript.SegmentVO;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaTypeFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;

/**
 * 会议管理接口（RESTful 风格：用 HTTP 方法表达动作，URL 只表示资源）
 *   POST   /api/meetings        上传
 *   GET    /api/meetings        列表
 *   GET    /api/meetings/{id}   详情
 *   DELETE /api/meetings/{id}   删除
 */
@RestController
@RequestMapping("/api/meetings")
@RequiredArgsConstructor
public class MeetingController {

    private final MeetingService meetingService;

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public Result<MeetingVO> upload(@RequestPart("file") MultipartFile file,
                                    @RequestParam(required = false) @Size(max = 200) String title,
                                    @RequestParam(required = false) @Size(max = 500) String hotwords,
                                    @RequestParam(required = false) @Min(1) @Max(20) Integer speakerNum,
                                    @RequestParam(required = false) LocalDate meetingDate,
                                    @RequestParam(required = false) @Size(max = 64) String project,
                                    @RequestParam(required = false) @Size(max = 255) String tags) {
        return Result.ok(meetingService.upload(file, title, hotwords, speakerNum, meetingDate, project, tags));
    }

    /**
     * 重新转写，可以顺便更新热词和参会人数（0 表示清空）。
     * POST /api/meetings/{id}/transcribe?hotwords=张三 李四&speakerNum=4
     */
    @PostMapping("/{id}/transcribe")
    public Result<MeetingVO> retranscribe(@PathVariable Long id,
                                          @RequestParam(required = false) @Size(max = 500) String hotwords,
                                          @RequestParam(required = false) @Min(0) @Max(20) Integer speakerNum) {
        return Result.ok(meetingService.retranscribe(id, hotwords, speakerNum));
    }

    /** 重新生成纪要，可选指定模板编码（如 default / tech_review / customer_interview / one_on_one） */
    @PostMapping("/{id}/summarize")
    public Result<MeetingVO> summarize(@PathVariable Long id,
                                       @RequestParam(required = false) String templateCode) {
        return Result.ok(meetingService.summarize(id, templateCode));
    }

    /** 会议纪要：概述、议题（要点 + 结论）、待办，每条都带出处 */
    @GetMapping("/{id}/summary")
    public Result<SummaryVO> summary(@PathVariable Long id) {
        return Result.ok(meetingService.summary(id));
    }

    /**
     * 处理进度推送（SSE）。前端：new EventSource('/api/meetings/1/events')，监听 progress 事件。
     * 注意这里不写 produces = text/event-stream：会议不存在时要返回 JSON 格式的 404，
     * 写了 produces 的话错误响应也会被要求是 event-stream 格式，转换失败。SseEmitter 自己会设置响应类型。
     */
    @GetMapping("/{id}/events")
    public SseEmitter events(@PathVariable Long id) {
        return meetingService.events(id);
    }

    /** 转写结果（按句，带时间戳和说话人） */
    @GetMapping("/{id}/transcript")
    public Result<List<SegmentVO>> transcript(@PathVariable Long id) {
        return Result.ok(meetingService.transcript(id));
    }

    /**
     * 会议的音视频文件，前端 <audio>/<video> 直接用这个地址播放。
     * 返回 Resource 时 Spring MVC 自动支持 HTTP Range：浏览器拖进度条、点出处跳到第 12 分钟时，
     * 只请求那一段字节（206 Partial Content），不用把几百 MB 的文件整个下载下来
     */
    /** 导出会议：md（纪要 Markdown）/ srt（字幕）/ txt（逐字稿） */
    @GetMapping("/{id}/export")
    public ResponseEntity<byte[]> export(@PathVariable Long id,
                                         @RequestParam(defaultValue = "md") String format) {
        MeetingExportService.ExportFile f = meetingService.export(id, format);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_TYPE, f.contentType())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(f.filename(), StandardCharsets.UTF_8).build().toString())
                .body(f.bytes());
    }

    @GetMapping("/{id}/media")
    public ResponseEntity<Resource> media(@PathVariable Long id) {
        MeetingService.MediaFile f = meetingService.media(id);
        MediaType type = MediaTypeFactory.getMediaType(f.storagePath()).orElse(MediaType.APPLICATION_OCTET_STREAM);
        return ResponseEntity.ok().contentType(type).body(new FileSystemResource(f.path()));
    }

    /** 大模型校对改了哪些句子（修改前后对照），方便用户核对 */
    @GetMapping("/{id}/corrections")
    public Result<List<CorrectionVO>> corrections(@PathVariable Long id) {
        return Result.ok(meetingService.corrections(id));
    }

    @GetMapping
    public Result<PageResult<MeetingVO>> list(@RequestParam(defaultValue = "1") @Min(1) long page,
                                              @RequestParam(defaultValue = "10") @Min(1) @Max(100) long size,
                                              @RequestParam(required = false) String keyword,
                                              @RequestParam(required = false) String project,
                                              @RequestParam(required = false) String tag,
                                              @RequestParam(required = false) LocalDate fromDate,
                                              @RequestParam(required = false) LocalDate toDate) {
        return Result.ok(meetingService.list(page, size, keyword, project, tag, fromDate, toDate));
    }

    @GetMapping("/facets")
    public Result<MeetingService.Facets> facets() {
        return Result.ok(meetingService.facets());
    }

    @GetMapping("/{id}")
    public Result<MeetingVO> get(@PathVariable Long id) {
        return Result.ok(meetingService.get(id));
    }

    public record UpdateMeetingRequest(@Size(max = 200) String title, LocalDate meetingDate,
                                       Boolean clearMeetingDate, @Size(max = 64) String project,
                                       List<String> tags) {
    }

    public record EditSegmentRequest(String text) {
    }

    public record UpdateSummaryRequest(String overview, List<com.meetingagent.summary.MeetingMinutes.Topic> topics) {
    }

    @PatchMapping("/{id}")
    public Result<MeetingVO> update(@PathVariable Long id, @RequestBody UpdateMeetingRequest req) {
        return Result.ok(meetingService.updateMetadata(id, req.title(), req.meetingDate(),
                Boolean.TRUE.equals(req.clearMeetingDate()), req.project(), req.tags()));
    }

    /** 人工编辑单句转写（保留原句到 raw_text 以便还原） */
    @PatchMapping("/{id}/transcript/{seq}")
    public Result<SegmentVO> editSegment(@PathVariable Long id, @PathVariable int seq,
                                         @RequestBody EditSegmentRequest req) {
        return Result.ok(meetingService.editSegment(id, seq, req.text()));
    }

    /** 还原单句转写到校对/修改前的识别原文 */
    @PostMapping("/{id}/transcript/{seq}/revert")
    public Result<SegmentVO> revertSegment(@PathVariable Long id, @PathVariable int seq) {
        return Result.ok(meetingService.revertSegment(id, seq));
    }

    /** 人工微调会议纪要（概述与议题） */
    @PutMapping("/{id}/summary")
    public Result<SummaryVO> updateSummary(@PathVariable Long id, @RequestBody UpdateSummaryRequest req) {
        return Result.ok(meetingService.updateSummary(id, req.overview(), req.topics()));
    }

    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        meetingService.delete(id);
        return Result.ok(null);
    }
}

package com.meetingagent.storage;

import com.meetingagent.common.Result;
import com.meetingagent.meeting.MeetingService;
import com.meetingagent.meeting.MeetingVO;
import com.meetingagent.storage.ChunkedUploadService.UploadMeta;
import com.meetingagent.storage.ChunkedUploadService.UploadStatus;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.time.LocalDate;

/**
 * 大文件分片上传 / 断点续传接口：
 *   POST   /api/uploads/init
 *   GET    /api/uploads/{uploadId}/status
 *   PUT    /api/uploads/{uploadId}/chunks/{index}
 *   POST   /api/uploads/{uploadId}/complete
 *   DELETE /api/uploads/{uploadId}
 */
@RestController
@RequestMapping("/api/uploads")
@RequiredArgsConstructor
public class ChunkedUploadController {

    private final ChunkedUploadService uploadService;
    private final MeetingService meetingService;

    public record InitRequest(String filename, long fileSize, Integer chunkSize) {
    }

    public record CompleteRequest(String title, String hotwords, Integer speakerNum,
                                  LocalDate meetingDate, String project, String tags) {
    }

    @PostMapping("/init")
    @ResponseStatus(HttpStatus.CREATED)
    public Result<UploadMeta> init(@RequestBody InitRequest req) {
        return Result.ok(uploadService.init(req.filename(), req.fileSize(), req.chunkSize()));
    }

    @GetMapping("/{uploadId}/status")
    public Result<UploadStatus> status(@PathVariable String uploadId) {
        return Result.ok(uploadService.status(uploadId));
    }

    @PutMapping("/{uploadId}/chunks/{index}")
    public Result<Void> uploadChunk(@PathVariable String uploadId, @PathVariable int index,
                                    HttpServletRequest request) throws IOException {
        uploadService.uploadChunk(uploadId, index, request.getInputStream());
        return Result.ok(null);
    }

    @PostMapping("/{uploadId}/complete")
    @ResponseStatus(HttpStatus.CREATED)
    public Result<MeetingVO> complete(@PathVariable String uploadId,
                                      @RequestBody(required = false) CompleteRequest req) {
        FileStorageService.StoredFile stored = uploadService.complete(uploadId);
        CompleteRequest r = req == null ? new CompleteRequest(null, null, null, null, null, null) : req;
        return Result.ok(meetingService.createFromStoredFile(
                stored, r.title(), r.hotwords(), r.speakerNum(), r.meetingDate(), r.project(), r.tags()));
    }

    @DeleteMapping("/{uploadId}")
    public Result<Void> abort(@PathVariable String uploadId) {
        uploadService.abort(uploadId);
        return Result.ok(null);
    }
}

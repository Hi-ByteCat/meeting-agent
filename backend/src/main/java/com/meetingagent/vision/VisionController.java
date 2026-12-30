package com.meetingagent.vision;

import com.meetingagent.common.Result;
import com.meetingagent.vision.VisionService.KeyframeVO;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

@RestController
@RequestMapping("/api/meetings/{id}/keyframes")
@RequiredArgsConstructor
public class VisionController {

    private final VisionService visionService;

    public record CaptionRequest(String caption) {
    }

    @GetMapping
    public Result<List<KeyframeVO>> list(@PathVariable Long id) {
        return Result.ok(visionService.listKeyframes(id));
    }

    @PostMapping("/extract")
    public Result<List<KeyframeVO>> extract(@PathVariable Long id) {
        return Result.ok(visionService.extractSync(id));
    }

    @PatchMapping("/{seq}")
    public Result<KeyframeVO> updateCaption(@PathVariable Long id, @PathVariable int seq,
                                            @RequestBody CaptionRequest req) {
        return Result.ok(visionService.updateCaption(id, seq, req.caption()));
    }

    @GetMapping("/{seq}/image")
    public ResponseEntity<Resource> image(@PathVariable Long id, @PathVariable int seq) {
        Path path = visionService.keyframeImagePath(id, seq);
        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_JPEG)
                .cacheControl(CacheControl.maxAge(Duration.ofHours(24)))
                .body(new FileSystemResource(path));
    }
}

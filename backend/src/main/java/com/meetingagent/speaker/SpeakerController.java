package com.meetingagent.speaker;

import com.meetingagent.common.Result;
import com.meetingagent.speaker.SpeakerService.MeetingSpeakerVO;
import com.meetingagent.speaker.SpeakerService.VoiceprintVO;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/**
 * 说话人命名与跨会议声纹库接口。
 */
@RestController
@RequiredArgsConstructor
public class SpeakerController {

    private final SpeakerService speakerService;

    public record RenameSpeakerRequest(String displayName, boolean saveVoiceprint) {
    }

    public record RenameVoiceprintRequest(String name) {
    }

    /** 列出某场会议的全部说话人（含名称、声纹匹配分、句数） */
    @GetMapping("/api/meetings/{id}/speakers")
    public Result<List<MeetingSpeakerVO>> meetingSpeakers(@PathVariable Long id) {
        return Result.ok(speakerService.listMeetingSpeakers(id));
    }

    /** 给会议里的说话人命名，可选同步登记到团队声纹库 */
    @PutMapping("/api/meetings/{id}/speakers/{speakerIndex}")
    public Result<MeetingSpeakerVO> renameSpeaker(@PathVariable Long id,
                                                  @PathVariable int speakerIndex,
                                                  @RequestBody RenameSpeakerRequest req) {
        return Result.ok(speakerService.renameSpeaker(id, speakerIndex, req.displayName(), req.saveVoiceprint()));
    }

    /** 使用当前团队声纹库重新匹配该会议的说话人 */
    @PostMapping("/api/meetings/{id}/speakers/match")
    public Result<List<MeetingSpeakerVO>> rematch(@PathVariable Long id,
                                                  @RequestParam(defaultValue = "false") boolean force) {
        return Result.ok(speakerService.rematchMeeting(id, force));
    }

    /** 查看所有团队声纹档案 */
    @GetMapping("/api/voiceprints")
    public Result<List<VoiceprintVO>> listVoiceprints() {
        return Result.ok(speakerService.listVoiceprints());
    }

    /** 上传一段单人语音样本直接登记声纹 */
    @PostMapping(value = "/api/voiceprints/enroll", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public Result<VoiceprintVO> enroll(@RequestParam("name") String name,
                                       @RequestPart("file") MultipartFile file) {
        return Result.ok(speakerService.enrollFromAudio(name, file));
    }

    /** 修改声纹档案姓名 */
    @PatchMapping("/api/voiceprints/{id}")
    public Result<VoiceprintVO> renameVoiceprint(@PathVariable Long id,
                                                 @RequestBody RenameVoiceprintRequest req) {
        return Result.ok(speakerService.renameVoiceprint(id, req.name()));
    }

    /** 删除声纹档案 */
    @DeleteMapping("/api/voiceprints/{id}")
    public Result<Void> deleteVoiceprint(@PathVariable Long id) {
        speakerService.deleteVoiceprint(id);
        return Result.ok(null);
    }
}

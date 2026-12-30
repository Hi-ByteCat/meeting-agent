package com.meetingagent.vision;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.meetingagent.common.BizException;
import com.meetingagent.common.MeetingProgressEvent;
import com.meetingagent.meeting.Meeting;
import com.meetingagent.meeting.MeetingMapper;
import com.meetingagent.meeting.MeetingStatus;
import com.meetingagent.storage.FileStorageService;
import com.meetingagent.storage.MediaKind;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;

/**
 * 视频关键帧（PPT / 共享屏幕）抽取与 VLM 视觉解析服务。
 */
@Slf4j
@Service
public class VisionService {

    private final MeetingKeyframeMapper keyframeMapper;
    private final MeetingMapper meetingMapper;
    private final FileStorageService storage;
    private final KeyframeExtractor extractor;
    private final VlmClient vlmClient;
    private final TaskExecutor executor;
    private final ApplicationEventPublisher events;
    private final boolean enabled;
    private final boolean auto;
    private final Semaphore vlmPermits = new Semaphore(3);

    public VisionService(MeetingKeyframeMapper keyframeMapper,
                         MeetingMapper meetingMapper,
                         FileStorageService storage,
                         KeyframeExtractor extractor,
                         VlmClient vlmClient,
                         @Qualifier("summaryExecutor") TaskExecutor executor,
                         ApplicationEventPublisher events,
                         @Value("${app.vision.enabled:true}") boolean enabled,
                         @Value("${app.vision.auto:true}") boolean auto) {
        this.keyframeMapper = keyframeMapper;
        this.meetingMapper = meetingMapper;
        this.storage = storage;
        this.extractor = extractor;
        this.vlmClient = vlmClient;
        this.executor = executor;
        this.events = events;
        this.enabled = enabled;
        this.auto = auto;
    }

    public record KeyframeVO(Long id, int seq, int timestampMs, String imageUrl, String caption) {
        static KeyframeVO from(MeetingKeyframe k) {
            return new KeyframeVO(k.getId(), k.getSeq(), k.getTimestampMs(),
                    "/api/meetings/" + k.getMeetingId() + "/keyframes/" + k.getSeq() + "/image",
                    k.getCaption());
        }
    }

    /** 视频会议转写完成后自动异步抽帧（不阻塞主流程；失败只记日志） */
    @EventListener(condition = "#event.stage == 'TRANSCRIBED'")
    public void onTranscribed(MeetingProgressEvent event) {
        if (!enabled || !auto) {
            return;
        }
        Meeting m = meetingMapper.selectById(event.meetingId());
        if (m == null || m.getMediaKind() != MediaKind.VIDEO) {
            return;
        }
        executor.execute(() -> {
            try {
                extractSync(event.meetingId());
            } catch (Exception e) {
                log.warn("会议 {} 自动抽取视频关键帧失败：{}", event.meetingId(), e.getMessage());
            }
        });
    }

    @EventListener(condition = "#event.stage == 'DELETED'")
    public void onDeleted(MeetingProgressEvent event) {
        keyframeMapper.delete(new LambdaQueryWrapper<MeetingKeyframe>()
                .eq(MeetingKeyframe::getMeetingId, event.meetingId()));
        try {
            Path dir = storage.absolutePath("keyframes/" + event.meetingId());
            KeyframeExtractor.clearDir(dir);
            Files.deleteIfExists(dir);
        } catch (Exception e) {
            log.warn("清理会议 {} 关键帧目录失败：{}", event.meetingId(), e.getMessage());
        }
    }

    public List<KeyframeVO> listKeyframes(Long meetingId) {
        ensureMeeting(meetingId);
        return listEntities(meetingId).stream().map(KeyframeVO::from).toList();
    }

    public List<MeetingKeyframe> listEntities(Long meetingId) {
        return keyframeMapper.selectList(new LambdaQueryWrapper<MeetingKeyframe>()
                .eq(MeetingKeyframe::getMeetingId, meetingId)
                .orderByAsc(MeetingKeyframe::getSeq));
    }

    public Path keyframeImagePath(Long meetingId, int seq) {
        MeetingKeyframe kf = keyframeMapper.selectOne(new LambdaQueryWrapper<MeetingKeyframe>()
                .eq(MeetingKeyframe::getMeetingId, meetingId)
                .eq(MeetingKeyframe::getSeq, seq));
        if (kf == null) {
            throw BizException.notFound("关键帧不存在：" + seq);
        }
        Path p = storage.absolutePath(kf.getImagePath());
        if (!Files.isRegularFile(p)) {
            throw BizException.notFound("关键帧图片文件不存在");
        }
        return p;
    }

    /** 手动触发抽取关键帧 + VLM 理解（同步返回抽取结果） */
    public List<KeyframeVO> extractSync(Long meetingId) {
        Meeting m = ensureMeeting(meetingId);
        if (m.getMediaKind() != MediaKind.VIDEO) {
            throw BizException.badRequest("只有视频会议才支持抽取屏幕关键帧");
        }
        Path videoPath = storage.absolutePath(m.getStoragePath());
        if (!Files.isRegularFile(videoPath)) {
            throw BizException.notFound("会议视频文件不存在");
        }
        String relDir = "keyframes/" + meetingId;
        Path outDir = storage.absolutePath(relDir);
        try {
            List<KeyframeExtractor.ExtractedFrame> frames = extractor.extract(videoPath, outDir);
            List<String> captions = describeAll(frames);
            keyframeMapper.delete(new LambdaQueryWrapper<MeetingKeyframe>()
                    .eq(MeetingKeyframe::getMeetingId, meetingId));
            List<MeetingKeyframe> rows = new ArrayList<>();
            for (int i = 0; i < frames.size(); i++) {
                KeyframeExtractor.ExtractedFrame f = frames.get(i);
                MeetingKeyframe row = new MeetingKeyframe();
                row.setMeetingId(meetingId);
                row.setSeq(f.seq());
                row.setTimestampMs(f.timestampMs());
                row.setImagePath(relDir + "/" + f.file().getFileName());
                row.setCaption(captions.get(i));
                rows.add(row);
            }
            if (!rows.isEmpty()) {
                keyframeMapper.insert(rows);
            }
            log.info("会议 {} 抽取关键帧完成：{} 帧（VLM 已解析 {} 帧）", meetingId, rows.size(),
                    rows.stream().filter(r -> StringUtils.hasText(r.getCaption())).count());
            if (m.getStatus() == MeetingStatus.DONE) {
                events.publishEvent(MeetingProgressEvent.of(meetingId, "REINDEX", "关键帧更新，重建索引"));
            }
            return listKeyframes(meetingId);
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new IllegalStateException("抽取关键帧失败：" + e.getMessage(), e);
        }
    }

    public KeyframeVO updateCaption(Long meetingId, int seq, String caption) {
        Meeting m = ensureMeeting(meetingId);
        MeetingKeyframe kf = keyframeMapper.selectOne(new LambdaQueryWrapper<MeetingKeyframe>()
                .eq(MeetingKeyframe::getMeetingId, meetingId)
                .eq(MeetingKeyframe::getSeq, seq));
        if (kf == null) {
            throw BizException.notFound("关键帧不存在：" + seq);
        }
        String clean = StringUtils.hasText(caption) ? caption.trim() : null;
        keyframeMapper.update(new LambdaUpdateWrapper<MeetingKeyframe>()
                .eq(MeetingKeyframe::getId, kf.getId())
                .set(MeetingKeyframe::getCaption, clean));
        kf.setCaption(clean);
        if (m.getStatus() == MeetingStatus.DONE) {
            events.publishEvent(MeetingProgressEvent.of(meetingId, "REINDEX", "关键帧说明更新，重建索引"));
        }
        return KeyframeVO.from(kf);
    }

    private List<String> describeAll(List<KeyframeExtractor.ExtractedFrame> frames) {
        List<String> captions = new ArrayList<>(frames.size());
        if (!vlmClient.isConfigured() || frames.isEmpty()) {
            for (int i = 0; i < frames.size(); i++) {
                captions.add(null);
            }
            return captions;
        }
        try (ExecutorService vt = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<String>> futures = new ArrayList<>();
            for (KeyframeExtractor.ExtractedFrame f : frames) {
                futures.add(vt.submit(() -> {
                    vlmPermits.acquire();
                    try {
                        return vlmClient.describe(f.file());
                    } catch (Exception e) {
                        log.warn("关键帧 {} VLM 解析失败：{}", f.file().getFileName(), e.getMessage());
                        return null;
                    } finally {
                        vlmPermits.release();
                    }
                }));
            }
            for (Future<String> fut : futures) {
                try {
                    captions.add(fut.get());
                } catch (Exception e) {
                    captions.add(null);
                }
            }
        }
        return captions;
    }

    private Meeting ensureMeeting(Long meetingId) {
        Meeting m = meetingMapper.selectById(meetingId);
        if (m == null) {
            throw BizException.notFound("会议不存在：" + meetingId);
        }
        return m;
    }
}

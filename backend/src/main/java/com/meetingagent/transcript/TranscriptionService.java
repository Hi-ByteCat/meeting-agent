package com.meetingagent.transcript;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.meetingagent.common.MeetingProgressEvent;
import com.meetingagent.glossary.GlossaryService;
import com.meetingagent.meeting.Meeting;
import com.meetingagent.meeting.MeetingMapper;
import com.meetingagent.meeting.MeetingStatus;
import com.meetingagent.storage.FileStorageService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;

/**
 * 转写任务调度：排队 → 调用 ASR → 保存结果 / 标记失败。
 *
 * 防止重复处理（面试重点）：
 * 状态变更都用"条件更新"：UPDATE meeting SET status='TRANSCRIBING' WHERE id=? AND status='QUEUED'。
 * 数据库保证同一行的更新是串行的，所以就算两个线程同时拿到同一个任务，也只有一个能更新成功（影响行数=1），
 * 另一个影响行数=0，直接放弃。这就是乐观锁 / CAS 的思想，不需要加分布式锁。
 */
@Slf4j
@Service
public class TranscriptionService {

    /** 允许（重新）提交转写的状态 */
    private static final List<MeetingStatus> SUBMITTABLE =
            List.of(MeetingStatus.UPLOADED, MeetingStatus.FAILED, MeetingStatus.TRANSCRIBED, MeetingStatus.DONE);

    private final MeetingMapper meetingMapper;
    private final TranscriptService transcriptService;
    private final AsrClient asrClient;
    private final FileStorageService storage;
    private final TaskExecutor executor;
    private final ApplicationEventPublisher events;
    private final TranscriptCorrector corrector;
    private final GlossaryService glossaryService;
    private final boolean correctionEnabled;
    private final int maxAttempts;
    private final long retryBackoffMs;

    public TranscriptionService(MeetingMapper meetingMapper, TranscriptService transcriptService,
                                AsrClient asrClient, FileStorageService storage,
                                TaskExecutor executor,
                                ApplicationEventPublisher events,
                                TranscriptCorrector corrector,
                                boolean correctionEnabled,
                                int maxAttempts,
                                Duration retryBackoff) {
        this(meetingMapper, transcriptService, asrClient, storage, executor, events, corrector, null,
                correctionEnabled, maxAttempts, retryBackoff);
    }

    @Autowired
    public TranscriptionService(MeetingMapper meetingMapper, TranscriptService transcriptService,
                                AsrClient asrClient, FileStorageService storage,
                                @Qualifier("asrExecutor") TaskExecutor executor,
                                ApplicationEventPublisher events,
                                TranscriptCorrector corrector,
                                GlossaryService glossaryService,
                                @Value("${app.correction.enabled}") boolean correctionEnabled,
                                @Value("${app.asr.max-attempts}") int maxAttempts,
                                @Value("${app.asr.retry-backoff}") Duration retryBackoff) {
        this.meetingMapper = meetingMapper;
        this.transcriptService = transcriptService;
        this.asrClient = asrClient;
        this.storage = storage;
        this.executor = executor;
        this.events = events;
        this.corrector = corrector;
        this.glossaryService = glossaryService;
        this.correctionEnabled = correctionEnabled;
        this.maxAttempts = maxAttempts;
        this.retryBackoffMs = retryBackoff.toMillis();
    }

    /**
     * 提交转写任务。
     * @return false 表示当前状态不允许提交（比如已经在排队或转写中）
     */
    public boolean enqueue(Long meetingId) {
        int updated = meetingMapper.update(new LambdaUpdateWrapper<Meeting>()
                .eq(Meeting::getId, meetingId)
                .in(Meeting::getStatus, SUBMITTABLE)
                .set(Meeting::getStatus, MeetingStatus.QUEUED)
                .set(Meeting::getErrorMsg, null));
        if (updated == 0) {
            return false;
        }
        events.publishEvent(MeetingProgressEvent.of(meetingId, "QUEUED", "已加入转写队列"));
        try {
            executor.execute(() -> process(meetingId));
        } catch (TaskRejectedException e) {
            markFailed(meetingId, "转写队列已满，请稍后重试");
        }
        return true;
    }

    /** 在 asr- 线程池里执行 */
    void process(Long meetingId) {
        int claimed = meetingMapper.update(new LambdaUpdateWrapper<Meeting>()
                .eq(Meeting::getId, meetingId)
                .eq(Meeting::getStatus, MeetingStatus.QUEUED)
                .set(Meeting::getStatus, MeetingStatus.TRANSCRIBING));
        if (claimed == 0) {
            log.info("会议 {} 已不在排队状态（可能已删除），跳过", meetingId);
            return;
        }
        events.publishEvent(MeetingProgressEvent.of(meetingId, "TRANSCRIBING", "正在识别语音"));
        long start = System.currentTimeMillis();
        try {
            Meeting m = meetingMapper.selectById(meetingId);
            if (m == null) {
                return;
            }
            String path = storage.absolutePath(m.getStoragePath()).toString();
            String effectiveHotwords = glossaryService == null
                    ? m.getHotwords()
                    : glossaryService.mergeHotwords(m.getHotwords());
            AsrClient.AsrResult result = transcribeWithRetry(meetingId, path, effectiveHotwords, m.getSpeakerNum());
            long elapsed = System.currentTimeMillis() - start;
            transcriptService.saveResult(meetingId, result, elapsed);
            log.info("会议 {} 转写完成：时长 {}s，{} 句，耗时 {}ms", meetingId,
                    Math.round(result.durationSec()), result.segments().size(), elapsed);
            // 先校对再发"转写完成"事件：后面的纪要、检索索引、Agent 用的都是校对后的文字
            String hint = glossaryService == null
                    ? m.getHotwords()
                    : glossaryService.buildCorrectionHint(m.getHotwords());
            correctQuietly(meetingId, hint);
            // 发布事件：纪要模块会监听它自动开始生成纪要（转写模块不需要知道纪要模块的存在）
            events.publishEvent(MeetingProgressEvent.of(meetingId, "TRANSCRIBED",
                    "转写完成，共 " + result.segments().size() + " 句"));
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();  // 恢复中断标志，让线程池知道这个线程被要求停止
            }
            log.warn("会议 {} 转写失败：{}", meetingId, e.getMessage());
            markFailed(meetingId, e.getMessage());
        }
    }

    /**
     * 只对"临时性"错误重试（显存被别人占满、服务重启中），并且间隔越来越长（指数退避），
     * 给对方恢复的时间；文件损坏这类错误重试也没用，直接失败。
     *
     * 简化处理：重试等待期间占着线程池的一个线程。更好的做法是放进延迟队列，
     * 到时间再取出来执行（第 6 步引入 Redis 后可以改造）。
     */
    private AsrClient.AsrResult transcribeWithRetry(Long meetingId, String path, String hotwords, Integer speakerNum)
            throws InterruptedException {
        for (int attempt = 1; ; attempt++) {
            try {
                return asrClient.transcribe(path, hotwords, speakerNum);
            } catch (AsrClient.AsrException e) {
                if (!e.isRetryable() || attempt >= maxAttempts) {
                    throw e;
                }
                long backoff = retryBackoffMs * (1L << (attempt - 1));   // 第 1 次等 1 倍，第 2 次等 2 倍……
                log.info("会议 {} 第 {} 次识别失败（{}），{}ms 后重试", meetingId, attempt, e.getMessage(), backoff);
                Thread.sleep(backoff);
            }
        }
    }

    /**
     * 大模型校对转写稿。失败只记日志、不让会议失败：校对是锦上添花，原始转写已经保存好了，
     * 后面的纪要照常生成（降级）。InterruptedException 照常抛出，让服务能正常停机。
     */
    private void correctQuietly(Long meetingId, String hotwords) throws InterruptedException {
        if (!correctionEnabled) {
            return;
        }
        events.publishEvent(MeetingProgressEvent.of(meetingId, "CORRECTING", "正在用大模型校对转写"));
        long start = System.currentTimeMillis();
        try {
            List<TranscriptSegment> segments = transcriptService.listEntities(meetingId);
            if (segments.isEmpty()) {
                return;
            }
            TranscriptCorrector.Result r = corrector.correct(segments, hotwords);
            int applied = transcriptService.applyCorrections(meetingId, r.accepted(), r.terms());
            log.info("会议 {} 校对完成：修改 {} 句，防护拒绝 {} 句，失败 {} 块，术语 {} 个，token {}+{}，耗时 {}ms",
                    meetingId, applied, r.rejected(), r.failedChunks(), r.terms().size(),
                    r.promptTokens(), r.completionTokens(), System.currentTimeMillis() - start);
            events.publishEvent(MeetingProgressEvent.of(meetingId, "CORRECTED", "校对完成，修改 " + applied + " 句"));
        } catch (RuntimeException e) {
            log.warn("会议 {} 转写校对失败，使用识别原文继续：{}", meetingId, e.toString());
            events.publishEvent(MeetingProgressEvent.of(meetingId, "CORRECTED", "校对失败，使用识别原文"));
        }
    }

    private void markFailed(Long meetingId, String reason) {
        String msg = reason == null ? "未知错误" : reason;
        meetingMapper.update(new LambdaUpdateWrapper<Meeting>()
                .eq(Meeting::getId, meetingId)
                .in(Meeting::getStatus, MeetingStatus.QUEUED, MeetingStatus.TRANSCRIBING)
                .set(Meeting::getStatus, MeetingStatus.FAILED)
                .set(Meeting::getErrorMsg, msg.length() > 900 ? msg.substring(0, 900) + "…" : msg));
        events.publishEvent(MeetingProgressEvent.end(meetingId, "FAILED", msg));
    }

    /**
     * 服务重启恢复：线程池里的任务在内存里，服务一重启就丢了，数据库里的会议会永远卡在
     * QUEUED / TRANSCRIBING。启动完成后把这些会议重新提交一遍。
     * （更彻底的方案是用 Redis / MQ 做持久化队列，第 6 步引入 Redis 后可以再升级）
     */
    @EventListener(ApplicationReadyEvent.class)
    public void recoverUnfinished() {
        List<Meeting> stuck = meetingMapper.selectList(new LambdaQueryWrapper<Meeting>()
                .in(Meeting::getStatus, MeetingStatus.QUEUED, MeetingStatus.TRANSCRIBING));
        for (Meeting m : stuck) {
            meetingMapper.update(new LambdaUpdateWrapper<Meeting>()
                    .eq(Meeting::getId, m.getId())
                    .eq(Meeting::getStatus, m.getStatus())
                    .set(Meeting::getStatus, MeetingStatus.UPLOADED));
            enqueue(m.getId());
        }
        if (!stuck.isEmpty()) {
            log.info("重新提交了 {} 个未完成的转写任务", stuck.size());
        }
    }
}

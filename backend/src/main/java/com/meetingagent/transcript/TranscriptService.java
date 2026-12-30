package com.meetingagent.transcript;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.meetingagent.common.BizException;
import com.meetingagent.common.MeetingProgressEvent;
import com.meetingagent.meeting.Meeting;
import com.meetingagent.meeting.MeetingMapper;
import com.meetingagent.meeting.MeetingStatus;
import com.meetingagent.speaker.SpeakerService;
import com.meetingagent.transcript.AsrClient.AsrResult;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 转写结果的读写。
 *
 * 为什么 saveResult 单独放在这个类里，而不是写在 TranscriptionService 里？
 * @Transactional 是靠 Spring 生成的代理对象实现的。同一个类里 this.saveResult() 这种"自调用"
 * 不经过代理，事务会悄悄失效。这是 Spring 事务最经典的坑之一，面试很常问。
 */
@Service
@RequiredArgsConstructor
public class TranscriptService {

    private final TranscriptSegmentMapper segmentMapper;
    private final MeetingMapper meetingMapper;
    private final SpeakerService speakerService;
    private final ApplicationEventPublisher events;

    /**
     * 保存识别结果并把会议状态改成 TRANSCRIBED，放在一个事务里：
     * 要么句子和状态一起保存成功，要么都不保存，不会出现"状态是已完成但句子是空的"。
     */
    @Transactional
    public void saveResult(Long meetingId, AsrResult result, long elapsedMs) {
        // 重新转写时先清掉旧结果
        segmentMapper.delete(new LambdaQueryWrapper<TranscriptSegment>().eq(TranscriptSegment::getMeetingId, meetingId));

        List<TranscriptSegment> rows = new ArrayList<>();
        for (int i = 0; i < result.segments().size(); i++) {
            AsrClient.AsrSegment s = result.segments().get(i);
            TranscriptSegment row = new TranscriptSegment();
            row.setMeetingId(meetingId);
            row.setSeq(i);
            row.setStartMs(s.startMs());
            row.setEndMs(s.endMs());
            row.setSpeaker(s.speaker());
            row.setText(s.text());
            rows.add(row);
        }
        if (!rows.isEmpty()) {
            // 批量插入：配合 JDBC URL 里的 rewriteBatchedStatements=true，
            // MySQL 驱动会把多条 INSERT 合并成一条 INSERT ... VALUES (...),(...)，比逐条插入快很多
            segmentMapper.insert(rows);
        }

        int updated = meetingMapper.update(new LambdaUpdateWrapper<Meeting>()
                .eq(Meeting::getId, meetingId)
                .eq(Meeting::getStatus, MeetingStatus.TRANSCRIBING)
                .set(Meeting::getStatus, MeetingStatus.TRANSCRIBED)
                .set(Meeting::getDurationSec, (int) Math.round(result.durationSec()))
                .set(Meeting::getAsrElapsedMs, (int) elapsedMs)
                .set(Meeting::getErrorMsg, null));
        if (updated == 0) {
            // 转写期间会议被删除了：抛异常让事务回滚，刚插入的句子也一起撤销
            throw new IllegalStateException("会议状态已变化（可能已被删除），放弃保存转写结果");
        }
        // 保存本场说话人并尝试与团队声纹库自动匹配，后续纪要与 RAG 自动使用真名
        speakerService.saveTranscribedSpeakers(meetingId, result.speakerEmbeddings(), result.segments());
    }

    public List<SegmentVO> listSegments(Long meetingId) {
        Map<Integer, String> names = speakerService.nameMap(meetingId);
        return listEntities(meetingId).stream().map(s -> SegmentVO.from(s, names)).toList();
    }

    public List<TranscriptSegment> listEntities(Long meetingId) {
        return segmentMapper.selectList(new LambdaQueryWrapper<TranscriptSegment>()
                .eq(TranscriptSegment::getMeetingId, meetingId)
                .orderByAsc(TranscriptSegment::getSeq));
    }

    public List<CorrectionVO> listCorrections(Long meetingId) {
        Map<Integer, String> names = speakerService.nameMap(meetingId);
        return segmentMapper.selectList(new LambdaQueryWrapper<TranscriptSegment>()
                        .eq(TranscriptSegment::getMeetingId, meetingId)
                        .isNotNull(TranscriptSegment::getRawText)
                        .orderByAsc(TranscriptSegment::getSeq))
                .stream().map(s -> CorrectionVO.from(s, names)).toList();
    }

    /**
     * 保存校对结果：被修改的句子把识别原文存进 raw_text，text 换成校对后的；同时记下提取出的术语。
     *
     * 条件更新 WHERE text = 修改前的原文：校对要调大模型，耗时几十秒，这期间用户可能点了"重新转写"，
     * 句子已经被新结果替换。只有原文没变时才写入，避免把旧的校对结果盖到新转写上（乐观锁的思路）。
     *
     * @return 实际写入的句子数
     */
    @Transactional
    public int applyCorrections(Long meetingId, List<TranscriptCorrector.Correction> corrections, List<String> terms) {
        int applied = 0;
        for (TranscriptCorrector.Correction c : corrections) {
            applied += segmentMapper.update(new LambdaUpdateWrapper<TranscriptSegment>()
                    .eq(TranscriptSegment::getMeetingId, meetingId)
                    .eq(TranscriptSegment::getSeq, c.seq())
                    .eq(TranscriptSegment::getText, c.before())
                    .isNull(TranscriptSegment::getRawText)
                    .set(TranscriptSegment::getText, c.after())
                    .set(TranscriptSegment::getRawText, c.before()));
        }
        String joined = String.join(" ", terms);
        meetingMapper.update(new LambdaUpdateWrapper<Meeting>()
                .eq(Meeting::getId, meetingId)
                .set(Meeting::getTerms, joined.isEmpty() ? null : joined.substring(0, Math.min(joined.length(), 1000))));
        return applied;
    }

    /** 人工编辑单句转写：首次修改把原句存进 raw_text 以便回退；改回原文则清空 raw_text */
    @Transactional
    public SegmentVO editSegment(Long meetingId, int seq, String newText) {
        if (!StringUtils.hasText(newText)) {
            throw BizException.badRequest("句子内容不能为空");
        }
        String trimmed = newText.trim();
        TranscriptSegment seg = segmentMapper.selectOne(new LambdaQueryWrapper<TranscriptSegment>()
                .eq(TranscriptSegment::getMeetingId, meetingId)
                .eq(TranscriptSegment::getSeq, seq));
        if (seg == null) {
            throw BizException.notFound("转写句子不存在：#" + seq);
        }
        if (trimmed.equals(seg.getText())) {
            return SegmentVO.from(seg, speakerService.nameMap(meetingId));
        }
        String rawText = seg.getRawText() == null ? seg.getText() : seg.getRawText();
        if (trimmed.equals(rawText)) {
            rawText = null;
        }
        segmentMapper.update(new LambdaUpdateWrapper<TranscriptSegment>()
                .eq(TranscriptSegment::getId, seg.getId())
                .set(TranscriptSegment::getText, trimmed)
                .set(TranscriptSegment::getRawText, rawText));
        seg.setText(trimmed);
        seg.setRawText(rawText);
        triggerReindexIfDone(meetingId, "人工编辑转写，重建索引");
        return SegmentVO.from(seg, speakerService.nameMap(meetingId));
    }

    /** 回退单句修改（还原为大模型校对/人工修改前的识别原文 raw_text） */
    @Transactional
    public SegmentVO revertSegment(Long meetingId, int seq) {
        TranscriptSegment seg = segmentMapper.selectOne(new LambdaQueryWrapper<TranscriptSegment>()
                .eq(TranscriptSegment::getMeetingId, meetingId)
                .eq(TranscriptSegment::getSeq, seq));
        if (seg == null) {
            throw BizException.notFound("转写句子不存在：#" + seq);
        }
        if (seg.getRawText() == null) {
            throw BizException.badRequest("该句没有可还原的原始文本");
        }
        String original = seg.getRawText();
        segmentMapper.update(new LambdaUpdateWrapper<TranscriptSegment>()
                .eq(TranscriptSegment::getId, seg.getId())
                .set(TranscriptSegment::getText, original)
                .set(TranscriptSegment::getRawText, null));
        seg.setText(original);
        seg.setRawText(null);
        triggerReindexIfDone(meetingId, "还原转写原文，重建索引");
        return SegmentVO.from(seg, speakerService.nameMap(meetingId));
    }

    private void triggerReindexIfDone(Long meetingId, String reason) {
        Meeting m = meetingMapper.selectById(meetingId);
        if (m != null && m.getStatus() == MeetingStatus.DONE) {
            events.publishEvent(MeetingProgressEvent.of(meetingId, "REINDEX", reason));
        }
    }
}

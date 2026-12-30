package com.meetingagent.speaker;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.meetingagent.common.BizException;
import com.meetingagent.common.MeetingProgressEvent;
import com.meetingagent.meeting.Meeting;
import com.meetingagent.meeting.MeetingMapper;
import com.meetingagent.meeting.MeetingStatus;
import com.meetingagent.storage.FileStorageService;
import com.meetingagent.summary.TodoItem;
import com.meetingagent.summary.TodoItemMapper;
import com.meetingagent.transcript.AsrClient;
import com.meetingagent.transcript.TranscriptSegment;
import com.meetingagent.transcript.TranscriptSegmentMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * 说话人命名与跨会议 CAM++ 声纹识别服务。
 */
@Slf4j
@Service
public class SpeakerService {

    private static final TypeReference<List<Float>> FLOAT_LIST = new TypeReference<>() {
    };

    private final MeetingSpeakerMapper meetingSpeakerMapper;
    private final VoiceprintProfileMapper voiceprintMapper;
    private final MeetingMapper meetingMapper;
    private final TranscriptSegmentMapper segmentMapper;
    private final TodoItemMapper todoMapper;
    private final AsrClient asrClient;
    private final FileStorageService storage;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher events;
    private final double matchThreshold;

    public SpeakerService(MeetingSpeakerMapper meetingSpeakerMapper,
                          VoiceprintProfileMapper voiceprintMapper,
                          MeetingMapper meetingMapper,
                          TranscriptSegmentMapper segmentMapper,
                          TodoItemMapper todoMapper,
                          AsrClient asrClient,
                          FileStorageService storage,
                          ObjectMapper objectMapper,
                          ApplicationEventPublisher events,
                          @Value("${app.voiceprint.match-threshold:0.55}") double matchThreshold) {
        this.meetingSpeakerMapper = meetingSpeakerMapper;
        this.voiceprintMapper = voiceprintMapper;
        this.meetingMapper = meetingMapper;
        this.segmentMapper = segmentMapper;
        this.todoMapper = todoMapper;
        this.asrClient = asrClient;
        this.storage = storage;
        this.objectMapper = objectMapper;
        this.events = events;
        this.matchThreshold = matchThreshold;
    }

    public record MeetingSpeakerVO(int speakerIndex, String displayName, Long voiceprintId,
                                   Double matchScore, boolean autoMatched, boolean hasEmbedding,
                                   long segmentCount) {
    }

    public record VoiceprintVO(Long id, String name, int sampleCount, Long sourceMeetingId,
                               LocalDateTime createdAt, LocalDateTime updatedAt) {
        public static VoiceprintVO from(VoiceprintProfile p) {
            return new VoiceprintVO(p.getId(), p.getName(), p.getSampleCount(), p.getSourceMeetingId(),
                    p.getCreatedAt(), p.getUpdatedAt());
        }
    }

    /**
     * 转写完成保存句子时同步保存本场说话人，并尝试用团队声纹库自动认人。
     */
    @Transactional
    public void saveTranscribedSpeakers(Long meetingId,
                                        List<AsrClient.SpeakerEmbedding> embeddings,
                                        List<AsrClient.AsrSegment> segments) {
        meetingSpeakerMapper.delete(new LambdaQueryWrapper<MeetingSpeaker>()
                .eq(MeetingSpeaker::getMeetingId, meetingId));

        Set<Integer> indices = new TreeSet<>();
        if (segments != null) {
            for (AsrClient.AsrSegment s : segments) {
                if (s.speaker() != null) {
                    indices.add(s.speaker());
                }
            }
        }
        Map<Integer, List<Float>> embMap = new HashMap<>();
        if (embeddings != null) {
            for (AsrClient.SpeakerEmbedding se : embeddings) {
                List<Float> norm = SpeakerMatcher.normalize(se.embedding());
                if (!norm.isEmpty()) {
                    indices.add(se.speaker());
                    embMap.put(se.speaker(), norm);
                }
            }
        }
        if (indices.isEmpty()) {
            return;
        }

        Map<Integer, SpeakerMatcher.Match> matched = matchAgainstProfiles(embMap);
        List<MeetingSpeaker> rows = new ArrayList<>();
        for (Integer idx : indices) {
            MeetingSpeaker ms = new MeetingSpeaker();
            ms.setMeetingId(meetingId);
            ms.setSpeakerIndex(idx);
            List<Float> vec = embMap.get(idx);
            ms.setEmbedding(vec == null ? null : toJson(vec));
            SpeakerMatcher.Match m = matched.get(idx);
            if (m != null) {
                ms.setDisplayName(m.name());
                ms.setVoiceprintId(m.voiceprintId());
                ms.setMatchScore(round4(m.score()));
                ms.setAutoMatched(true);
            } else {
                ms.setAutoMatched(false);
            }
            rows.add(ms);
        }
        meetingSpeakerMapper.insert(rows);
        if (!matched.isEmpty()) {
            log.info("会议 {} 声纹自动匹配成功 {} 位说话人：{}", meetingId, matched.size(),
                    matched.entrySet().stream()
                            .map(e -> "说话人" + e.getKey() + "->" + e.getValue().name()
                                    + "(" + String.format("%.2f", e.getValue().score()) + ")")
                            .collect(Collectors.joining(", ")));
        }
    }

    /** 查单场会议的说话人映射表：speakerIndex -> displayName（仅包含已命名的） */
    public Map<Integer, String> nameMap(Long meetingId) {
        List<MeetingSpeaker> rows = meetingSpeakerMapper.selectList(new LambdaQueryWrapper<MeetingSpeaker>()
                .eq(MeetingSpeaker::getMeetingId, meetingId));
        Map<Integer, String> map = new HashMap<>();
        for (MeetingSpeaker ms : rows) {
            if (ms.getSpeakerIndex() != null && StringUtils.hasText(ms.getDisplayName())) {
                map.put(ms.getSpeakerIndex(), ms.getDisplayName().trim());
            }
        }
        return map;
    }

    /** 批量查多场会议的说话人映射表：meetingId -> (speakerIndex -> displayName) */
    public Map<Long, Map<Integer, String>> nameMaps(Set<Long> meetingIds) {
        if (meetingIds == null || meetingIds.isEmpty()) {
            return Map.of();
        }
        List<MeetingSpeaker> rows = meetingSpeakerMapper.selectList(new LambdaQueryWrapper<MeetingSpeaker>()
                .in(MeetingSpeaker::getMeetingId, meetingIds));
        Map<Long, Map<Integer, String>> out = new HashMap<>();
        for (MeetingSpeaker ms : rows) {
            if (ms.getSpeakerIndex() != null && StringUtils.hasText(ms.getDisplayName())) {
                out.computeIfAbsent(ms.getMeetingId(), k -> new HashMap<>())
                        .put(ms.getSpeakerIndex(), ms.getDisplayName().trim());
            }
        }
        return out;
    }

    public static String resolveName(Integer speaker, Map<Integer, String> names) {
        if (speaker == null) {
            return "未知";
        }
        if (names != null) {
            String custom = names.get(speaker);
            if (StringUtils.hasText(custom)) {
                return custom;
            }
        }
        return "说话人" + speaker;
    }

    public List<MeetingSpeakerVO> listMeetingSpeakers(Long meetingId) {
        ensureMeetingExists(meetingId);
        List<TranscriptSegment> segs = segmentMapper.selectList(new LambdaQueryWrapper<TranscriptSegment>()
                .eq(TranscriptSegment::getMeetingId, meetingId));
        Map<Integer, Long> counts = segs.stream()
                .filter(s -> s.getSpeaker() != null)
                .collect(Collectors.groupingBy(TranscriptSegment::getSpeaker, Collectors.counting()));

        List<MeetingSpeaker> rows = meetingSpeakerMapper.selectList(new LambdaQueryWrapper<MeetingSpeaker>()
                .eq(MeetingSpeaker::getMeetingId, meetingId)
                .orderByAsc(MeetingSpeaker::getSpeakerIndex));
        Map<Integer, MeetingSpeaker> byIdx = rows.stream()
                .collect(Collectors.toMap(MeetingSpeaker::getSpeakerIndex, r -> r, (a, b) -> a));

        Set<Integer> allIndices = new TreeSet<>(counts.keySet());
        allIndices.addAll(byIdx.keySet());

        List<MeetingSpeakerVO> out = new ArrayList<>();
        for (Integer idx : allIndices) {
            MeetingSpeaker ms = byIdx.get(idx);
            out.add(new MeetingSpeakerVO(
                    idx,
                    ms == null ? null : ms.getDisplayName(),
                    ms == null ? null : ms.getVoiceprintId(),
                    ms == null ? null : ms.getMatchScore(),
                    ms != null && Boolean.TRUE.equals(ms.getAutoMatched()),
                    ms != null && StringUtils.hasText(ms.getEmbedding()),
                    counts.getOrDefault(idx, 0L)
            ));
        }
        return out;
    }

    /**
     * 给会议中的某个说话人命名（传空字符串则清除名称），可选同步写入/融合到团队声纹库。
     * 同时更新该会议待办中的旧负责人名称，并在会议已完成时触发异步重建 ES 索引。
     */
    @Transactional
    public MeetingSpeakerVO renameSpeaker(Long meetingId, int speakerIndex, String rawName, boolean saveVoiceprint) {
        Meeting meeting = ensureMeetingExists(meetingId);
        if (speakerIndex < 0 || speakerIndex > 50) {
            throw BizException.badRequest("说话人编号不合法：" + speakerIndex);
        }
        String newName = StringUtils.hasText(rawName) ? rawName.trim() : null;
        if (newName != null && newName.length() > 64) {
            throw BizException.badRequest("说话人姓名不能超过 64 个字");
        }

        MeetingSpeaker ms = meetingSpeakerMapper.selectOne(new LambdaQueryWrapper<MeetingSpeaker>()
                .eq(MeetingSpeaker::getMeetingId, meetingId)
                .eq(MeetingSpeaker::getSpeakerIndex, speakerIndex));
        String oldName = ms == null ? null : ms.getDisplayName();
        if (ms == null) {
            ms = new MeetingSpeaker();
            ms.setMeetingId(meetingId);
            ms.setSpeakerIndex(speakerIndex);
            ms.setDisplayName(newName);
            ms.setAutoMatched(false);
            meetingSpeakerMapper.insert(ms);
        } else {
            ms.setDisplayName(newName);
            ms.setAutoMatched(false);
            if (newName == null) {
                ms.setVoiceprintId(null);
                ms.setMatchScore(null);
            }
            meetingSpeakerMapper.updateById(ms);
        }

        if (saveVoiceprint && newName != null) {
            List<Float> vec = parseVec(ms.getEmbedding());
            if (!vec.isEmpty()) {
                VoiceprintProfile profile = upsertVoiceprint(newName, vec, meetingId);
                ms.setVoiceprintId(profile.getId());
                ms.setMatchScore(1.0);
                meetingSpeakerMapper.updateById(ms);
            }
        }

        // 同步更新本场会议待办里的负责人名称（旧的"说话人N"或旧名字 -> 新名字）
        String fallbackLabel = "说话人" + speakerIndex;
        String targetOwner = newName != null ? newName : fallbackLabel;
        List<String> oldOwners = new ArrayList<>();
        oldOwners.add(fallbackLabel);
        if (StringUtils.hasText(oldName) && !oldName.equals(targetOwner)) {
            oldOwners.add(oldName);
        }
        todoMapper.update(new LambdaUpdateWrapper<TodoItem>()
                .eq(TodoItem::getMeetingId, meetingId)
                .in(TodoItem::getOwner, oldOwners)
                .set(TodoItem::getOwner, targetOwner));

        if (meeting.getStatus() == MeetingStatus.DONE) {
            events.publishEvent(MeetingProgressEvent.of(meetingId, "REINDEX", "说话人名称更新，重建索引"));
        }
        return listMeetingSpeakers(meetingId).stream()
                .filter(v -> v.speakerIndex() == speakerIndex)
                .findFirst()
                .orElseThrow();
    }

    /** 对一场已转写完成的会议重新执行声纹匹配（只覆盖未人工命名的说话人，除非 force=true） */
    @Transactional
    public List<MeetingSpeakerVO> rematchMeeting(Long meetingId, boolean force) {
        Meeting meeting = ensureMeetingExists(meetingId);
        List<MeetingSpeaker> rows = meetingSpeakerMapper.selectList(new LambdaQueryWrapper<MeetingSpeaker>()
                .eq(MeetingSpeaker::getMeetingId, meetingId));
        Map<Integer, List<Float>> embMap = new HashMap<>();
        for (MeetingSpeaker ms : rows) {
            boolean manuallyNamed = StringUtils.hasText(ms.getDisplayName()) && !Boolean.TRUE.equals(ms.getAutoMatched());
            if (!force && manuallyNamed) {
                continue;
            }
            List<Float> vec = parseVec(ms.getEmbedding());
            if (!vec.isEmpty()) {
                embMap.put(ms.getSpeakerIndex(), vec);
            }
        }
        Map<Integer, SpeakerMatcher.Match> matched = matchAgainstProfiles(embMap);
        boolean changed = false;
        for (MeetingSpeaker ms : rows) {
            SpeakerMatcher.Match m = matched.get(ms.getSpeakerIndex());
            if (m != null) {
                String prev = ms.getDisplayName();
                ms.setDisplayName(m.name());
                ms.setVoiceprintId(m.voiceprintId());
                ms.setMatchScore(round4(m.score()));
                ms.setAutoMatched(true);
                meetingSpeakerMapper.updateById(ms);
                if (!Objects.equals(prev, m.name())) {
                    changed = true;
                    todoMapper.update(new LambdaUpdateWrapper<TodoItem>()
                            .eq(TodoItem::getMeetingId, meetingId)
                            .in(TodoItem::getOwner, prev == null
                                    ? List.of("说话人" + ms.getSpeakerIndex())
                                    : List.of("说话人" + ms.getSpeakerIndex(), prev))
                            .set(TodoItem::getOwner, m.name()));
                }
            }
        }
        if (changed && meeting.getStatus() == MeetingStatus.DONE) {
            events.publishEvent(MeetingProgressEvent.of(meetingId, "REINDEX", "声纹匹配更新，重建索引"));
        }
        return listMeetingSpeakers(meetingId);
    }

    public List<VoiceprintVO> listVoiceprints() {
        return voiceprintMapper.selectList(new LambdaQueryWrapper<VoiceprintProfile>()
                        .orderByDesc(VoiceprintProfile::getUpdatedAt)
                        .orderByDesc(VoiceprintProfile::getId))
                .stream().map(VoiceprintVO::from).toList();
    }

    /** 直接上传单人音频样本登记声纹档案（调用 asr-service 的 /voiceprint/extract） */
    @Transactional
    public VoiceprintVO enrollFromAudio(String name, MultipartFile file) {
        if (!StringUtils.hasText(name) || name.trim().length() > 64) {
            throw BizException.badRequest("姓名不能为空且不超过 64 字");
        }
        FileStorageService.StoredFile stored = storage.store(file);
        try {
            List<Float> vec = asrClient.extractVoiceprint(storage.absolutePath(stored.relativePath()).toString());
            VoiceprintProfile profile = upsertVoiceprint(name.trim(), vec, null);
            return VoiceprintVO.from(profile);
        } finally {
            storage.delete(stored.relativePath());
        }
    }

    @Transactional
    public VoiceprintVO renameVoiceprint(Long id, String rawName) {
        if (!StringUtils.hasText(rawName) || rawName.trim().length() > 64) {
            throw BizException.badRequest("姓名不能为空且不超过 64 字");
        }
        String newName = rawName.trim();
        VoiceprintProfile p = voiceprintMapper.selectById(id);
        if (p == null) {
            throw BizException.notFound("声纹档案不存在：" + id);
        }
        boolean duplicate = voiceprintMapper.exists(new LambdaQueryWrapper<VoiceprintProfile>()
                .eq(VoiceprintProfile::getName, newName)
                .ne(VoiceprintProfile::getId, id));
        if (duplicate) {
            throw BizException.conflict("已存在同名声纹档案：" + newName);
        }
        p.setName(newName);
        voiceprintMapper.updateById(p);
        // 同步更新通过该声纹自动匹配的会议说话人显示名
        meetingSpeakerMapper.update(new LambdaUpdateWrapper<MeetingSpeaker>()
                .eq(MeetingSpeaker::getVoiceprintId, id)
                .set(MeetingSpeaker::getDisplayName, newName));
        return VoiceprintVO.from(voiceprintMapper.selectById(id));
    }

    @Transactional
    public void deleteVoiceprint(Long id) {
        if (voiceprintMapper.deleteById(id) == 0) {
            throw BizException.notFound("声纹档案不存在：" + id);
        }
        meetingSpeakerMapper.update(new LambdaUpdateWrapper<MeetingSpeaker>()
                .eq(MeetingSpeaker::getVoiceprintId, id)
                .set(MeetingSpeaker::getVoiceprintId, null));
    }

    @EventListener(condition = "#event.stage == 'DELETED'")
    public void onMeetingDeleted(MeetingProgressEvent event) {
        meetingSpeakerMapper.delete(new LambdaQueryWrapper<MeetingSpeaker>()
                .eq(MeetingSpeaker::getMeetingId, event.meetingId()));
    }

    private VoiceprintProfile upsertVoiceprint(String name, List<Float> incoming, Long sourceMeetingId) {
        VoiceprintProfile existing = voiceprintMapper.selectOne(new LambdaQueryWrapper<VoiceprintProfile>()
                .eq(VoiceprintProfile::getName, name));
        if (existing == null) {
            VoiceprintProfile p = new VoiceprintProfile();
            p.setName(name);
            p.setEmbedding(toJson(SpeakerMatcher.normalize(incoming)));
            p.setSampleCount(1);
            p.setSourceMeetingId(sourceMeetingId);
            voiceprintMapper.insert(p);
            return p;
        }
        List<Float> oldVec = parseVec(existing.getEmbedding());
        int count = existing.getSampleCount() == null ? 1 : existing.getSampleCount();
        List<Float> blended = SpeakerMatcher.blend(oldVec, count, incoming);
        existing.setEmbedding(toJson(blended));
        existing.setSampleCount(count + 1);
        if (sourceMeetingId != null) {
            existing.setSourceMeetingId(sourceMeetingId);
        }
        voiceprintMapper.updateById(existing);
        return existing;
    }

    private Map<Integer, SpeakerMatcher.Match> matchAgainstProfiles(Map<Integer, List<Float>> embMap) {
        if (embMap.isEmpty()) {
            return Map.of();
        }
        List<VoiceprintProfile> all = voiceprintMapper.selectList(null);
        if (all.isEmpty()) {
            return Map.of();
        }
        List<SpeakerMatcher.ProfileCandidate> candidates = new ArrayList<>();
        for (VoiceprintProfile p : all) {
            List<Float> vec = parseVec(p.getEmbedding());
            if (!vec.isEmpty()) {
                candidates.add(new SpeakerMatcher.ProfileCandidate(p.getId(), p.getName(), vec));
            }
        }
        return SpeakerMatcher.match(embMap, candidates, matchThreshold);
    }

    private Meeting ensureMeetingExists(Long meetingId) {
        Meeting m = meetingMapper.selectById(meetingId);
        if (m == null) {
            throw BizException.notFound("会议不存在：" + meetingId);
        }
        return m;
    }

    private String toJson(List<Float> vec) {
        try {
            return objectMapper.writeValueAsString(vec);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("序列化声纹向量失败", e);
        }
    }

    private List<Float> parseVec(String json) {
        if (!StringUtils.hasText(json)) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, FLOAT_LIST);
        } catch (JsonProcessingException e) {
            return List.of();
        }
    }

    private static double round4(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }
}

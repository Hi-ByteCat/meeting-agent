package com.meetingagent.meeting;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.meetingagent.auth.AuthContext;
import com.meetingagent.common.BizException;
import com.meetingagent.common.MeetingProgressEvent;
import com.meetingagent.common.PageResult;
import com.meetingagent.common.ProgressHub;
import com.meetingagent.summary.SummaryService;
import com.meetingagent.summary.SummaryVO;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.meetingagent.storage.FileStorageService;
import com.meetingagent.storage.FileStorageService.StoredFile;
import com.meetingagent.transcript.CorrectionVO;
import com.meetingagent.transcript.SegmentVO;
import com.meetingagent.transcript.TranscriptService;
import com.meetingagent.transcript.TranscriptionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@Slf4j
@Service
@RequiredArgsConstructor
public class MeetingService {

    private final MeetingMapper meetingMapper;
    private final FileStorageService storage;
    private final TranscriptionService transcriptionService;
    private final TranscriptService transcriptService;
    private final SummaryService summaryService;
    private final MeetingExportService exportService;
    private final ProgressHub progressHub;
    private final ApplicationEventPublisher events;

    /**
     * 上传会议文件并创建记录。
     *
     * 一致性问题（面试常问）：文件存在磁盘、记录存在数据库，两者没法放进同一个事务。
     * 这里的做法是"先存文件，再写库；写库失败就删掉文件"（补偿），保证不会出现
     * 数据库里有记录但文件不存在的情况。最坏情况是删除补偿也失败，留下一个孤儿文件，
     * 可以靠定时任务清理，危害比"有记录没文件"小得多。
     */
    public MeetingVO upload(MultipartFile file, String title, String hotwords, Integer speakerNum) {
        return upload(file, title, hotwords, speakerNum, null, null, null);
    }

    public MeetingVO upload(MultipartFile file, String title, String hotwords, Integer speakerNum,
                            LocalDate meetingDate, String project, String tags) {
        StoredFile stored = storage.store(file);
        return createFromStoredFile(stored, title, hotwords, speakerNum, meetingDate, project, tags);
    }

    /** 供普通上传和分片合并上传共用：落库并在失败时补偿删除磁盘文件 */
    public MeetingVO createFromStoredFile(StoredFile stored, String title, String hotwords, Integer speakerNum,
                                          LocalDate meetingDate, String project, String tags) {
        Meeting m = new Meeting();
        try {
            m.setTitle(StringUtils.hasText(title) ? title.trim() : defaultTitle(stored.originalFilename()));
            m.setMeetingDate(meetingDate != null ? meetingDate : LocalDate.now());
            m.setProject(cleanProject(project));
            m.setTags(MeetingVO.joinTags(MeetingVO.parseTags(tags)));
            m.setOriginalFilename(stored.originalFilename());
            m.setStoragePath(stored.relativePath());
            m.setFileSize(stored.size());
            m.setMediaKind(stored.kind());
            m.setHotwords(StringUtils.hasText(hotwords) ? hotwords.trim() : null);
            m.setSpeakerNum(speakerNum);
            m.setStatus(MeetingStatus.UPLOADED);
            m.setOwnerUserId(AuthContext.currentUserId());
            meetingMapper.insert(m);   // 插入后 MyBatis-Plus 会把自增 id 回填到 m 里
            log.info("会议已上传：id={}, 文件={}, 大小={}B", m.getId(), stored.originalFilename(), stored.size());
        } catch (RuntimeException e) {
            storage.delete(stored.relativePath());
            throw e;
        }
        // 记录已经存好，之后的步骤失败也不能删文件，用户可以重新提交转写
        transcriptionService.enqueue(m.getId());
        return get(m.getId());         // 重新查一次，拿到数据库生成的 created_at、最新状态等字段
    }

    /**
     * 重新转写（比如失败后重试，或者补充了热词、参会人数）。
     * speakerNum 传 0 表示清空（改回让模型自己估计人数），不传表示不修改
     */
    public MeetingVO retranscribe(Long id, String hotwords, Integer speakerNum) {
        Meeting m = getEntity(id);
        if (speakerNum != null) {
            m.setSpeakerNum(speakerNum == 0 ? null : speakerNum);
            meetingMapper.update(new LambdaUpdateWrapper<Meeting>()
                    .eq(Meeting::getId, id).set(Meeting::getSpeakerNum, m.getSpeakerNum()));
        }
        if (hotwords != null) {
            m.setHotwords(StringUtils.hasText(hotwords) ? hotwords.trim() : null);
            meetingMapper.update(new LambdaUpdateWrapper<Meeting>()
                    .eq(Meeting::getId, id).set(Meeting::getHotwords, m.getHotwords()));
        }
        if (!transcriptionService.enqueue(id)) {
            throw BizException.conflict("会议当前状态为 " + m.getStatus() + "，不能重新转写");
        }
        return get(id);
    }

    public List<SegmentVO> transcript(Long id) {
        getEntity(id);  // 校验会议存在
        return transcriptService.listSegments(id);
    }

    public List<CorrectionVO> corrections(Long id) {
        getEntity(id);
        return transcriptService.listCorrections(id);
    }

    public SegmentVO editSegment(Long id, int seq, String text) {
        getEntity(id);
        return transcriptService.editSegment(id, seq, text);
    }

    public SegmentVO revertSegment(Long id, int seq) {
        getEntity(id);
        return transcriptService.revertSegment(id, seq);
    }

    public MeetingVO updateMetadata(Long id, String title, LocalDate meetingDate, boolean clearMeetingDate,
                                    String project, List<String> tags) {
        Meeting m = getEntity(id);
        LambdaUpdateWrapper<Meeting> uw = new LambdaUpdateWrapper<Meeting>().eq(Meeting::getId, id);
        boolean changed = false;
        boolean titleChanged = false;
        if (title != null) {
            if (!StringUtils.hasText(title) || title.trim().length() > 200) {
                throw BizException.badRequest("会议标题不能为空且不超过 200 字");
            }
            uw.set(Meeting::getTitle, title.trim());
            changed = true;
            titleChanged = !title.trim().equals(m.getTitle());
        }
        if (clearMeetingDate) {
            uw.set(Meeting::getMeetingDate, null);
            changed = true;
        } else if (meetingDate != null) {
            uw.set(Meeting::getMeetingDate, meetingDate);
            changed = true;
        }
        if (project != null) {
            uw.set(Meeting::getProject, cleanProject(project));
            changed = true;
        }
        if (tags != null) {
            uw.set(Meeting::getTags, MeetingVO.joinTags(tags));
            changed = true;
        }
        if (!changed) {
            throw BizException.badRequest("未提供需要更新的字段");
        }
        meetingMapper.update(uw);
        if (titleChanged && m.getStatus() == MeetingStatus.DONE) {
            events.publishEvent(MeetingProgressEvent.of(id, "REINDEX", "会议标题更新，重建索引"));
        }
        return get(id);
    }

    public SummaryVO updateSummary(Long id, String overview, List<com.meetingagent.summary.MeetingMinutes.Topic> topics) {
        getEntity(id);
        return summaryService.update(id, overview, topics);
    }

    public MeetingExportService.ExportFile export(Long id, String format) {
        return exportService.export(getEntity(id), format);
    }

    /** 重新生成纪要（可指定纪要模板，如 tech_review / customer_interview / one_on_one） */
    public MeetingVO summarize(Long id, String templateCode) {
        Meeting m = getEntity(id);
        if (!summaryService.enqueue(id, templateCode)) {
            throw BizException.conflict("会议当前状态为 " + m.getStatus() + "，不能生成纪要（需要转写已完成，且纪要不在生成中）");
        }
        return get(id);
    }

    public SummaryVO summary(Long id) {
        getEntity(id);
        return summaryService.get(id);
    }

    /** 订阅处理进度（SSE） */
    public SseEmitter events(Long id) {
        Meeting m = getEntity(id);
        return progressHub.subscribe(id, m.getStatus().name());
    }

    public MeetingVO get(Long id) {
        return MeetingVO.from(getEntity(id));
    }

    public record Facets(List<String> projects, List<String> tags) {
    }

    /** 列出所有出现过的项目与标签（供前端筛选下拉框使用） */
    public Facets facets() {
        List<Meeting> all = meetingMapper.selectList(new LambdaQueryWrapper<Meeting>()
                .select(Meeting::getId, Meeting::getProject, Meeting::getTags));
        Set<String> projects = new LinkedHashSet<>();
        Set<String> tags = new LinkedHashSet<>();
        for (Meeting m : all) {
            if (m == null) {
                continue;
            }
            if (StringUtils.hasText(m.getProject())) {
                projects.add(m.getProject().trim());
            }
            tags.addAll(MeetingVO.parseTags(m.getTags()));
        }
        return new Facets(List.copyOf(projects), List.copyOf(tags));
    }

    /** 分页查询，支持标题关键词、项目、标签、开会日期范围过滤 */
    public PageResult<MeetingVO> list(long page, long size, String keyword, String project, String tag,
                                      LocalDate fromDate, LocalDate toDate) {
        LambdaQueryWrapper<Meeting> query = buildFilterQuery(keyword, project, tag, fromDate, toDate)
                .orderByDesc(Meeting::getMeetingDate)
                .orderByDesc(Meeting::getCreatedAt)
                .orderByDesc(Meeting::getId);
        Page<Meeting> result = meetingMapper.selectPage(Page.of(page, size), query);
        return PageResult.of(result, MeetingVO::from);
    }

    /** 按元数据条件筛出符合条件的会议 ID（供 RAG / Agent 结构化过滤使用） */
    public List<Long> findIdsByMetadata(String project, String tag, LocalDate fromDate, LocalDate toDate) {
        return meetingMapper.selectList(buildFilterQuery(null, project, tag, fromDate, toDate)
                        .select(Meeting::getId))
                .stream().map(Meeting::getId).toList();
    }

    public static LambdaQueryWrapper<Meeting> buildFilterQuery(String keyword, String project, String tag,
                                                               LocalDate fromDate, LocalDate toDate) {
        LambdaQueryWrapper<Meeting> q = new LambdaQueryWrapper<Meeting>()
                .like(StringUtils.hasText(keyword), Meeting::getTitle, keyword == null ? null : keyword.trim())
                .eq(StringUtils.hasText(project), Meeting::getProject, project == null ? null : project.trim())
                .like(StringUtils.hasText(tag), Meeting::getTags, tag == null ? null : tag.trim());
        if (fromDate != null) {
            q.and(w -> w.ge(Meeting::getMeetingDate, fromDate)
                    .or(o -> o.isNull(Meeting::getMeetingDate).ge(Meeting::getCreatedAt, fromDate.atStartOfDay())));
        }
        if (toDate != null) {
            q.and(w -> w.le(Meeting::getMeetingDate, toDate)
                    .or(o -> o.isNull(Meeting::getMeetingDate).lt(Meeting::getCreatedAt, toDate.plusDays(1).atStartOfDay())));
        }
        return q;
    }

    private static String cleanProject(String project) {
        if (!StringUtils.hasText(project)) {
            return null;
        }
        String p = project.trim();
        return p.length() <= 64 ? p : p.substring(0, 64);
    }

    /** 逻辑删除记录，同时删除磁盘上的文件释放空间（记录保留，方便审计） */
    public void delete(Long id) {
        Meeting m = getEntity(id);
        meetingMapper.deleteById(id);
        storage.delete(m.getStoragePath());
        // 通知其他模块（RAG 索引会监听这个事件，删掉这场会议的检索数据）
        events.publishEvent(MeetingProgressEvent.end(id, "DELETED", "会议已删除"));
        log.info("会议已删除：id={}", id);
    }

    public record MediaFile(Path path, String storagePath) {
    }

    /** 会议的音视频文件（前端播放、点击出处跳转到对应时间） */
    public MediaFile media(Long id) {
        Meeting m = getEntity(id);
        Path p = storage.absolutePath(m.getStoragePath());
        if (!Files.isRegularFile(p)) {
            throw BizException.notFound("会议文件不存在");
        }
        return new MediaFile(p, m.getStoragePath());
    }

    Meeting getEntity(Long id) {
        Meeting m = meetingMapper.selectById(id);
        if (m == null) {
            throw BizException.notFound("会议不存在：" + id);
        }
        return m;
    }

    /** 没填标题时，用文件名（去掉扩展名）当标题 */
    private static String defaultTitle(String filename) {
        String name = StringUtils.stripFilenameExtension(StringUtils.getFilename(filename));
        return StringUtils.hasText(name) ? name : "未命名会议";
    }
}

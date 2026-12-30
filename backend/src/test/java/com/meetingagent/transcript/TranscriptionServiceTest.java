package com.meetingagent.transcript;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import com.meetingagent.common.MeetingProgressEvent;
import com.meetingagent.meeting.Meeting;
import com.meetingagent.meeting.MeetingMapper;
import com.meetingagent.storage.FileStorageService;
import com.meetingagent.transcript.AsrClient.AsrException;
import com.meetingagent.transcript.AsrClient.AsrResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.task.SyncTaskExecutor;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 转写调度的单元测试：用 Mockito 模拟数据库和识别服务，只测"重试策略"这段逻辑。
 * SyncTaskExecutor 让任务在当前线程同步执行，测试里不用等异步结果。
 */
class TranscriptionServiceTest {

    MeetingMapper meetingMapper = mock(MeetingMapper.class);
    TranscriptService transcriptService = mock(TranscriptService.class);
    AsrClient asrClient = mock(AsrClient.class);
    FileStorageService storage = mock(FileStorageService.class);
    TranscriptCorrector corrector = mock(TranscriptCorrector.class);
    ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);

    TranscriptionService service;

    static final AsrResult OK = new AsrResult(10, "你好", List.of(), 1);

    /**
     * LambdaUpdateWrapper 里的 Meeting::getStatus 要靠 MyBatis-Plus 启动时建立的"实体 → 表"映射缓存
     * 才能翻译成列名 status。单元测试不启动 MyBatis，所以手动初始化一次。
     */
    @BeforeAll
    static void initTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""), Meeting.class);
    }

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        // 所有条件更新都"成功"（影响 1 行）
        when(meetingMapper.update(any(Wrapper.class))).thenReturn(1);
        Meeting m = new Meeting();
        m.setId(1L);
        m.setStoragePath("a.wav");
        when(meetingMapper.selectById(1L)).thenReturn(m);
        when(storage.absolutePath("a.wav")).thenReturn(Path.of("/data/a.wav"));

        TranscriptSegment seg = new TranscriptSegment();
        seg.setSeq(0);
        seg.setText("你好");
        when(transcriptService.listEntities(1L)).thenReturn(List.of(seg));

        service = new TranscriptionService(meetingMapper, transcriptService, asrClient, storage,
                new SyncTaskExecutor(), events, corrector, true, 3, Duration.ZERO);  // 测试里重试不等待
    }

    @Test
    void 临时错误会重试_第三次成功后保存结果() {
        when(asrClient.transcribe(anyString(), any(), any()))
                .thenThrow(new AsrException("显存不足", true, null))
                .thenThrow(new AsrException("显存不足", true, null))
                .thenReturn(OK);

        service.enqueue(1L);

        verify(asrClient, times(3)).transcribe(anyString(), any(), any());
        verify(transcriptService).saveResult(eq(1L), eq(OK), anyLong());
    }

    @Test
    void 不可重试的错误只调用一次_不保存结果() {
        when(asrClient.transcribe(anyString(), any(), any()))
                .thenThrow(new AsrException("文件损坏", false, null));

        service.enqueue(1L);

        verify(asrClient, times(1)).transcribe(anyString(), any(), any());
        verify(transcriptService, never()).saveResult(anyLong(), any(), anyLong());
    }

    @Test
    void 临时错误一直不恢复_最多尝试3次() {
        when(asrClient.transcribe(anyString(), any(), any()))
                .thenThrow(new AsrException("连不上", true, null));

        service.enqueue(1L);

        verify(asrClient, times(3)).transcribe(anyString(), any(), any());
        verify(transcriptService, never()).saveResult(anyLong(), any(), anyLong());
    }

    @Test
    void 校对失败不影响转写_照常发出转写完成事件() throws Exception {
        when(asrClient.transcribe(anyString(), any(), any())).thenReturn(OK);
        when(corrector.correct(any(), any())).thenThrow(new RuntimeException("大模型超时"));

        service.enqueue(1L);

        verify(transcriptService).saveResult(eq(1L), eq(OK), anyLong());
        verify(transcriptService, never()).applyCorrections(anyLong(), any(), any());
        verify(events).publishEvent((Object) argThat(e -> e instanceof MeetingProgressEvent p && "TRANSCRIBED".equals(p.stage())));
        verify(events, never()).publishEvent((Object) argThat(e -> e instanceof MeetingProgressEvent p && "FAILED".equals(p.stage())));
    }

    @Test
    void 校对成功后写入修改_再发转写完成事件() throws Exception {
        when(asrClient.transcribe(anyString(), any(), any())).thenReturn(OK);
        var fix = new TranscriptCorrector.Correction(0, "你好", "您好");
        when(corrector.correct(any(), any())).thenReturn(
                new TranscriptCorrector.Result(List.of(fix), 0, List.of("术语"), 10, 5, 0));

        service.enqueue(1L);

        var order = inOrder(transcriptService, events);
        order.verify(transcriptService).applyCorrections(1L, List.of(fix), List.of("术语"));
        order.verify(events).publishEvent((Object) argThat(e -> e instanceof MeetingProgressEvent p && "TRANSCRIBED".equals(p.stage())));
    }

    @Test
    @SuppressWarnings("unchecked")
    void 状态不允许时不提交任务() {
        when(meetingMapper.update(any(Wrapper.class))).thenReturn(0);  // 条件更新没命中

        boolean submitted = service.enqueue(1L);

        org.assertj.core.api.Assertions.assertThat(submitted).isFalse();
        verifyNoInteractions(asrClient);
    }
}

package com.meetingagent.summary;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 返回给前端的纪要。refs 从句子编号展开成"第几秒、谁、说了什么"，前端可以直接显示出处、点击跳转到录音位置。
 */
public record SummaryVO(Long meetingId, String overview, List<TopicVO> topics, List<TodoVO> todos,
                        Stats stats, LocalDateTime updatedAt) {

    public record RefVO(int seq, int startMs, Integer speaker, String speakerName, String text) {
    }

    public record TopicVO(String title, String summary, List<String> conclusions, List<RefVO> refs) {
    }

    public record TodoVO(Long id, String task, String owner, String due, String status, List<RefVO> refs) {
    }

    public record Stats(String model, String templateCode, int chunks, int promptTokens, int completionTokens,
                        int elapsedMs, int invalidRefs) {
        public Stats(String model, int chunks, int promptTokens, int completionTokens, int elapsedMs, int invalidRefs) {
            this(model, "default", chunks, promptTokens, completionTokens, elapsedMs, invalidRefs);
        }
    }
}

package com.meetingagent.meeting;

import com.meetingagent.storage.MediaKind;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;

/**
 * 返回给前端的会议信息（VO = View Object）。
 */
public record MeetingVO(
        Long id,
        String title,
        LocalDate meetingDate,
        String project,
        List<String> tags,
        String originalFilename,
        Long fileSize,
        MediaKind mediaKind,
        String hotwords,
        Integer speakerNum,
        String terms,
        Integer durationSec,
        Integer asrElapsedMs,
        MeetingStatus status,
        String errorMsg,
        LocalDateTime createdAt,
        LocalDateTime updatedAt) {

    public static MeetingVO from(Meeting m) {
        return new MeetingVO(m.getId(), m.getTitle(), m.getMeetingDate(), m.getProject(), parseTags(m.getTags()),
                m.getOriginalFilename(), m.getFileSize(), m.getMediaKind(), m.getHotwords(), m.getSpeakerNum(),
                m.getTerms(), m.getDurationSec(), m.getAsrElapsedMs(), m.getStatus(), m.getErrorMsg(),
                m.getCreatedAt(), m.getUpdatedAt());
    }

    public static List<String> parseTags(String raw) {
        if (!StringUtils.hasText(raw)) {
            return List.of();
        }
        return Arrays.stream(raw.split("[,，\\s]+"))
                .map(String::trim)
                .filter(StringUtils::hasText)
                .distinct()
                .toList();
    }

    public static String joinTags(List<String> tags) {
        if (tags == null || tags.isEmpty()) {
            return null;
        }
        List<String> clean = tags.stream()
                .filter(StringUtils::hasText)
                .map(String::trim)
                .distinct()
                .toList();
        if (clean.isEmpty()) {
            return null;
        }
        String joined = String.join(",", clean);
        return joined.length() <= 255 ? joined : joined.substring(0, 255);
    }
}

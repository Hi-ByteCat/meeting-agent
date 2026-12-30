package com.meetingagent.storage;

import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/** 媒体类型：视频和音频都抽取音轨做语音识别，前端按类型选用 video / audio 播放器 */
public enum MediaKind {
    AUDIO(Set.of("mp3", "wav", "m4a", "flac", "aac", "ogg")),
    VIDEO(Set.of("mp4", "mov", "mkv", "avi", "webm"));

    private final Set<String> extensions;

    MediaKind(Set<String> extensions) {
        this.extensions = extensions;
    }

    /** 根据扩展名判断类型；不在白名单里的返回空 */
    public static Optional<MediaKind> fromExtension(String ext) {
        if (ext == null) {
            return Optional.empty();
        }
        String lower = ext.toLowerCase(Locale.ROOT);
        for (MediaKind kind : values()) {
            if (kind.extensions.contains(lower)) {
                return Optional.of(kind);
            }
        }
        return Optional.empty();
    }
}

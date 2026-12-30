package com.meetingagent.storage;

import com.meetingagent.common.BizException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 文件存储的单元测试：不启动 Spring、不连数据库，只测这一个类，跑起来很快。
 * @TempDir 由 JUnit 创建一个临时目录，测试结束自动删除。
 */
class FileStorageServiceTest {

    @TempDir
    Path tempDir;

    FileStorageService storage;

    @BeforeEach
    void setUp() {
        storage = new FileStorageService(tempDir.toString());
    }

    @Test
    void 存储音频文件_按UUID重命名并识别类型() throws Exception {
        var file = new MockMultipartFile("file", "周例会.MP3", "audio/mpeg", new byte[]{1, 2, 3});

        var stored = storage.store(file);

        assertThat(stored.kind()).isEqualTo(MediaKind.AUDIO);
        assertThat(stored.originalFilename()).isEqualTo("周例会.MP3");
        assertThat(stored.size()).isEqualTo(3);
        assertThat(stored.relativePath()).endsWith(".mp3").doesNotContain("周例会");
        assertThat(Files.readAllBytes(storage.absolutePath(stored.relativePath()))).containsExactly(1, 2, 3);
    }

    @Test
    void 识别视频文件() {
        var file = new MockMultipartFile("file", "a.mkv", "video/x-matroska", new byte[]{1});
        assertThat(storage.store(file).kind()).isEqualTo(MediaKind.VIDEO);
    }

    @Test
    void 拒绝不在白名单里的文件类型() {
        var file = new MockMultipartFile("file", "shell.sh", "text/plain", new byte[]{1});
        assertThatThrownBy(() -> storage.store(file)).isInstanceOf(BizException.class);
    }

    @Test
    void 拒绝没有扩展名的文件() {
        var file = new MockMultipartFile("file", "noext", "application/octet-stream", new byte[]{1});
        assertThatThrownBy(() -> storage.store(file)).isInstanceOf(BizException.class);
    }

    @Test
    void 拒绝空文件() {
        var file = new MockMultipartFile("file", "a.mp3", "audio/mpeg", new byte[0]);
        assertThatThrownBy(() -> storage.store(file)).isInstanceOf(BizException.class);
    }

    @Test
    void 文件名带路径穿越时_仍然存进存储目录() {
        var file = new MockMultipartFile("file", "../../etc/evil.mp3", "audio/mpeg", new byte[]{1});

        var stored = storage.store(file);

        assertThat(storage.absolutePath(stored.relativePath())).startsWith(tempDir);
    }

    @Test
    void 删除时拒绝存储目录以外的路径() throws Exception {
        Path outside = Files.writeString(tempDir.getParent().resolve("outside-" + System.nanoTime() + ".txt"), "x");
        try {
            storage.delete("../" + outside.getFileName());
            assertThat(outside).exists();   // 没被删掉
        } finally {
            Files.deleteIfExists(outside);
        }
    }

    @Test
    void 删除存储目录内的文件() {
        var stored = storage.store(new MockMultipartFile("file", "a.wav", "audio/wav", new byte[]{1}));
        storage.delete(stored.relativePath());
        assertThat(storage.absolutePath(stored.relativePath())).doesNotExist();
    }
}

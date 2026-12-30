package com.meetingagent.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.meetingagent.storage.ChunkedUploadService;
import com.meetingagent.storage.FileStorageService;
import com.meetingagent.transcript.AsrClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class Feature8EngineeringTest {

    @Test
    void passwordHashAndStatelessTokenVerification() {
        String hash = AuthService.hashPassword("secret123");
        assertThat(AuthService.verifyPassword("secret123", hash)).isTrue();
        assertThat(AuthService.verifyPassword("wrong", hash)).isFalse();

        AuthService auth = new AuthService(null, new ObjectMapper(), true, "test-secret-key",
                "admin", "admin123", Duration.ofDays(1));
        String token = auth.issueToken(7L, "alice", "爱丽丝", "ADMIN", System.currentTimeMillis() + 60_000);
        AuthContext.Principal p = auth.verifyToken(token);
        assertThat(p).isNotNull();
        assertThat(p.userId()).isEqualTo(7L);
        assertThat(p.username()).isEqualTo("alice");
        assertThat(p.isAdmin()).isTrue();

        // 篡改签名或过期 token 均应拒绝
        assertThat(auth.verifyToken(token + "x")).isNull();
        String expired = auth.issueToken(7L, "alice", "爱丽丝", "USER", System.currentTimeMillis() - 1000);
        assertThat(auth.verifyToken(expired)).isNull();
    }

    @Test
    void chunkedUploadSupportsStatusResumeAndMerge(@TempDir Path tempDir) throws Exception {
        FileStorageService storage = new FileStorageService(tempDir.toString());
        ChunkedUploadService svc = new ChunkedUploadService(storage, new ObjectMapper());

        byte[] part0 = new byte[300_000];
        byte[] part1 = new byte[120_000];
        part0[0] = 42;
        part1[part1.length - 1] = 99;

        var meta = svc.init("demo.mp4", part0.length + part1.length, 300_000);
        assertThat(meta.totalChunks()).isEqualTo(2);

        svc.uploadChunk(meta.uploadId(), 0, new ByteArrayInputStream(part0));
        assertThat(svc.status(meta.uploadId()).uploadedChunks()).containsExactly(0);

        svc.uploadChunk(meta.uploadId(), 1, new ByteArrayInputStream(part1));
        assertThat(svc.status(meta.uploadId()).uploadedChunks()).containsExactly(0, 1);

        var stored = svc.complete(meta.uploadId());
        assertThat(stored.size()).isEqualTo(part0.length + part1.length);
        byte[] merged = Files.readAllBytes(storage.absolutePath(stored.relativePath()));
        assertThat(merged[0]).isEqualTo((byte) 42);
        assertThat(merged[merged.length - 1]).isEqualTo((byte) 99);
    }

    @Test
    void cloudWhisperVerboseJsonParsesSegments() {
        AsrClient client = new AsrClient("http://127.0.0.1:18610", Duration.ofSeconds(10));
        String json = """
                {
                  "duration": 12.5,
                  "text": "大家好，今天开周会。",
                  "segments": [
                    {"start": 0.5, "end": 3.2, "text": "大家好，"},
                    {"start": 3.2, "end": 6.8, "text": "今天开周会。"}
                  ]
                }
                """;
        AsrClient.AsrResult r = client.parseWhisperVerboseJson(json, 1.2);
        assertThat(r.durationSec()).isEqualTo(12.5);
        assertThat(r.segments()).hasSize(2);
        assertThat(r.segments().get(0).startMs()).isEqualTo(500);
        assertThat(r.segments().get(1).text()).isEqualTo("今天开周会。");
    }
}

package com.meetingagent.storage;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.meetingagent.common.BizException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 大文件分片上传与断点续传服务：
 * 避免几百 MB ~ 数 GB 会议录像在单次 multipart 上传中超时或断网重传整文件。
 * 临时分片保存在 app.storage.root/_chunks/{uploadId}/ 下，合并后移入正式日期目录并清理临时分片。
 */
@Slf4j
@Service
public class ChunkedUploadService {

    public static final int DEFAULT_CHUNK_SIZE = 5 * 1024 * 1024; // 5 MB
    private static final long MAX_TOTAL_SIZE = 2L * 1024 * 1024 * 1024; // 2 GB
    private static final Pattern SAFE_ID = Pattern.compile("^[A-Za-z0-9_-]{8,64}$");
    private static final DateTimeFormatter DATE_DIR = DateTimeFormatter.ofPattern("yyyy/MM/dd");

    private final FileStorageService storage;
    private final ObjectMapper objectMapper;

    public ChunkedUploadService(FileStorageService storage, ObjectMapper objectMapper) {
        this.storage = storage;
        this.objectMapper = objectMapper;
    }

    public record UploadMeta(String uploadId, String originalFilename, long fileSize, int chunkSize,
                             int totalChunks, MediaKind kind) {
    }

    public record UploadStatus(String uploadId, int totalChunks, List<Integer> uploadedChunks) {
    }

    public UploadMeta init(String originalFilename, long fileSize, Integer chunkSize) {
        if (!StringUtils.hasText(originalFilename)) {
            throw BizException.badRequest("文件名不能为空");
        }
        if (fileSize <= 0 || fileSize > MAX_TOTAL_SIZE) {
            throw BizException.badRequest("文件大小必须在 1 字节到 2 GB 之间");
        }
        String clean = StringUtils.cleanPath(originalFilename);
        String ext = StringUtils.getFilenameExtension(clean);
        MediaKind kind = MediaKind.fromExtension(ext)
                .orElseThrow(() -> BizException.badRequest("不支持的文件类型：" + ext));

        int cSize = (chunkSize == null || chunkSize < 256 * 1024 || chunkSize > 20 * 1024 * 1024)
                ? DEFAULT_CHUNK_SIZE : chunkSize;
        int totalChunks = (int) ((fileSize + cSize - 1) / cSize);
        String uploadId = UUID.randomUUID().toString();
        UploadMeta meta = new UploadMeta(uploadId, clean, fileSize, cSize, totalChunks, kind);

        Path dir = chunkDir(uploadId);
        try {
            Files.createDirectories(dir);
            objectMapper.writeValue(dir.resolve("meta.json").toFile(), meta);
        } catch (IOException e) {
            throw new UncheckedIOException("初始化分片上传失败", e);
        }
        return meta;
    }

    public UploadStatus status(String uploadId) {
        UploadMeta meta = readMeta(uploadId);
        return new UploadStatus(uploadId, meta.totalChunks(), listUploadedChunks(chunkDir(uploadId)));
    }

    public void uploadChunk(String uploadId, int index, InputStream data) {
        UploadMeta meta = readMeta(uploadId);
        if (index < 0 || index >= meta.totalChunks()) {
            throw BizException.badRequest("分片序号越界：" + index + "（共 " + meta.totalChunks() + " 片）");
        }
        Path part = chunkDir(uploadId).resolve(String.format("chunk_%06d.part", index));
        Path tmp = chunkDir(uploadId).resolve(String.format("chunk_%06d.tmp", index));
        try {
            Files.copy(data, tmp, StandardCopyOption.REPLACE_EXISTING);
            Files.move(tmp, part, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new UncheckedIOException("写入分片失败", e);
        }
    }

    /** 校验所有分片完整后顺序合并为正式文件，并清理临时目录 */
    public FileStorageService.StoredFile complete(String uploadId) {
        UploadMeta meta = readMeta(uploadId);
        Path dir = chunkDir(uploadId);
        for (int i = 0; i < meta.totalChunks(); i++) {
            if (!Files.isRegularFile(dir.resolve(String.format("chunk_%06d.part", i)))) {
                throw BizException.badRequest("缺少第 " + i + " 个分片，请继续上传后再合并");
            }
        }
        String ext = StringUtils.getFilenameExtension(meta.originalFilename());
        String relative = LocalDate.now().format(DATE_DIR) + "/" + UUID.randomUUID() + "." + ext.toLowerCase();
        Path target = storage.absolutePath(relative);
        long written = 0;
        try {
            Files.createDirectories(target.getParent());
            try (OutputStream out = Files.newOutputStream(target)) {
                for (int i = 0; i < meta.totalChunks(); i++) {
                    Path part = dir.resolve(String.format("chunk_%06d.part", i));
                    written += Files.copy(part, out);
                }
            }
        } catch (IOException e) {
            storage.delete(relative);
            throw new UncheckedIOException("合并分片失败", e);
        }
        cleanup(dir);
        log.info("分片上传合并完成：uploadId={}, 文件={}, 大小={}B", uploadId, meta.originalFilename(), written);
        return new FileStorageService.StoredFile(relative, meta.originalFilename(), written, meta.kind());
    }

    public void abort(String uploadId) {
        if (!SAFE_ID.matcher(uploadId == null ? "" : uploadId).matches()) {
            return;
        }
        cleanup(chunkDir(uploadId));
    }

    private UploadMeta readMeta(String uploadId) {
        if (!SAFE_ID.matcher(uploadId == null ? "" : uploadId).matches()) {
            throw BizException.badRequest("非法的 uploadId");
        }
        Path metaFile = chunkDir(uploadId).resolve("meta.json");
        if (!Files.isRegularFile(metaFile)) {
            throw BizException.notFound("上传会话不存在或已过期：" + uploadId);
        }
        try {
            return objectMapper.readValue(metaFile.toFile(), UploadMeta.class);
        } catch (IOException e) {
            throw new IllegalStateException("上传元数据损坏", e);
        }
    }

    private Path chunkDir(String uploadId) {
        return storage.absolutePath("_chunks/" + uploadId);
    }

    private static List<Integer> listUploadedChunks(Path dir) {
        List<Integer> list = new ArrayList<>();
        try (Stream<Path> s = Files.list(dir)) {
            s.map(p -> p.getFileName().toString())
                    .filter(n -> n.startsWith("chunk_") && n.endsWith(".part"))
                    .forEach(n -> list.add(Integer.parseInt(n.substring(6, n.length() - 5))));
        } catch (IOException ignored) {
            // 忽略
        }
        list.sort(Comparator.naturalOrder());
        return list;
    }

    private static void cleanup(Path dir) {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> s = Files.list(dir)) {
            for (Path p : s.toList()) {
                Files.deleteIfExists(p);
            }
            Files.deleteIfExists(dir);
        } catch (IOException e) {
            log.warn("清理分片目录失败：{}", e.getMessage());
        }
    }
}

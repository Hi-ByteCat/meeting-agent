package com.meetingagent.storage;

import com.meetingagent.common.BizException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

/**
 * 文件存储：把上传的会议文件存到本地磁盘。
 *
 * 安全要点（面试常问"文件上传有哪些安全问题"）：
 *   1. 扩展名白名单：只接受音视频，防止上传 .jsp/.sh 等可执行文件
 *   2. 不用用户给的文件名当存储路径：文件名可能带 "../"（路径穿越），所以用 UUID 重新命名
 *   3. 删除时校验路径必须在存储根目录内，防止被利用删掉其他文件
 *
 * 以后要换成 MinIO / 阿里云 OSS，只需要改这个类，业务代码不用动。
 */
@Slf4j
@Service
public class FileStorageService {

    private static final DateTimeFormatter DATE_DIR = DateTimeFormatter.ofPattern("yyyy/MM/dd");

    private final Path root;

    public FileStorageService(@Value("${app.storage.root}") String root) {
        this.root = Path.of(root).toAbsolutePath().normalize();
        try {
            Files.createDirectories(this.root);
        } catch (IOException e) {
            throw new UncheckedIOException("无法创建存储目录：" + this.root, e);
        }
        log.info("文件存储目录：{}", this.root);
    }

    /** 存储结果：relativePath 存进数据库（不存绝对路径，换机器部署也不受影响） */
    public record StoredFile(String relativePath, String originalFilename, long size, MediaKind kind) {
    }

    public StoredFile store(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw BizException.badRequest("文件不能为空");
        }
        String original = StringUtils.cleanPath(file.getOriginalFilename() == null ? "" : file.getOriginalFilename());
        String ext = StringUtils.getFilenameExtension(original);
        MediaKind kind = MediaKind.fromExtension(ext)
                .orElseThrow(() -> BizException.badRequest("不支持的文件类型，请上传音频（mp3/wav/m4a/flac/aac/ogg）或视频（mp4/mov/mkv/avi/webm）"));

        // 按日期分目录，避免一个目录里文件太多
        String relative = LocalDate.now().format(DATE_DIR) + "/" + UUID.randomUUID() + "." + ext.toLowerCase();
        Path target = resolveInsideRoot(relative);
        try {
            Files.createDirectories(target.getParent());
            file.transferTo(target);
        } catch (IOException e) {
            throw new UncheckedIOException("保存文件失败", e);
        }
        return new StoredFile(relative, original, file.getSize(), kind);
    }

    /** 删除文件。失败只记日志：文件删不掉不应该影响业务操作 */
    public void delete(String relativePath) {
        try {
            Files.deleteIfExists(resolveInsideRoot(relativePath));
        } catch (IOException | BizException e) {
            log.warn("删除文件失败：{}，原因：{}", relativePath, e.getMessage());
        }
    }

    /** 读取文件时用（第 3 步语音识别要用到） */
    public Path absolutePath(String relativePath) {
        return resolveInsideRoot(relativePath);
    }

    private Path resolveInsideRoot(String relativePath) {
        Path p = root.resolve(relativePath).normalize();
        if (!p.startsWith(root)) {
            throw BizException.badRequest("非法的文件路径");
        }
        return p;
    }
}

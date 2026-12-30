package com.meetingagent.vision;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 基于 ffmpeg 场景变化检测抽取视频会议关键帧（如共享屏幕 / PPT 翻页）。
 *
 * 思路：
 *   1. 使用 select='gt(scene,threshold)' + showinfo 找出画面发生明显变化的帧及其精确 pts_time；
 *   2. 过滤间隔小于 minIntervalSec 的连续动画帧，并将总帧数控制在 maxFrames 以内；
 *   3. 若视频画面基本静止（场景检测无结果），降级为按均匀时间间隔抽样。
 */
@Slf4j
@Component
public class KeyframeExtractor {

    private static final Pattern PTS_TIME = Pattern.compile("pts_time:([0-9]+(?:\\.[0-9]+)?)");

    private final double sceneThreshold;
    private final int minIntervalSec;
    private final int maxFrames;

    public KeyframeExtractor(@Value("${app.vision.scene-threshold:0.28}") double sceneThreshold,
                             @Value("${app.vision.min-interval-sec:5}") int minIntervalSec,
                             @Value("${app.vision.max-frames:24}") int maxFrames) {
        this.sceneThreshold = sceneThreshold;
        this.minIntervalSec = minIntervalSec;
        this.maxFrames = maxFrames;
    }

    public record ExtractedFrame(int seq, int timestampMs, Path file) {
    }

    public List<ExtractedFrame> extract(Path videoPath, Path outputDir) throws IOException, InterruptedException {
        Files.createDirectories(outputDir);
        clearDir(outputDir);

        Path tempDir = outputDir.resolve("_raw");
        Files.createDirectories(tempDir);
        try {
            String filter = String.format(
                    "select='eq(n\\,0)+gt(scene\\,%.2f)',scale='min(1280,iw)':-2,showinfo", sceneThreshold);
            String stderr = runFfmpeg(List.of(
                    "ffmpeg", "-nostdin", "-y", "-i", videoPath.toString(),
                    "-vf", filter, "-vsync", "vfr", "-q:v", "4",
                    tempDir.resolve("frame_%04d.jpg").toString()
            ));
            List<Integer> timestamps = parsePtsMillis(stderr);
            List<Path> rawFiles = listJpgs(tempDir);
            if (rawFiles.isEmpty()) {
                // 降级：均匀抽帧（每 60 秒 1 帧，最多 maxFrames 帧）
                stderr = runFfmpeg(List.of(
                        "ffmpeg", "-nostdin", "-y", "-i", videoPath.toString(),
                        "-vf", "fps=1/60,scale='min(1280,iw)':-2,showinfo", "-frames:v", String.valueOf(maxFrames),
                        "-q:v", "4", tempDir.resolve("frame_%04d.jpg").toString()
                ));
                timestamps = parsePtsMillis(stderr);
                rawFiles = listJpgs(tempDir);
            }

            List<Integer> selectedIndices = selectIndices(timestamps, rawFiles.size(), minIntervalSec * 1000, maxFrames);
            List<ExtractedFrame> result = new ArrayList<>();
            for (int i = 0; i < selectedIndices.size(); i++) {
                int idx = selectedIndices.get(i);
                Path dst = outputDir.resolve(String.format("kf_%03d.jpg", i));
                Files.move(rawFiles.get(idx), dst);
                int tsMs = idx < timestamps.size() ? timestamps.get(idx) : i * 60_000;
                result.add(new ExtractedFrame(i, tsMs, dst));
            }
            return result;
        } finally {
            clearDir(tempDir);
            Files.deleteIfExists(tempDir);
        }
    }

    static List<Integer> parsePtsMillis(String ffmpegStderr) {
        List<Integer> out = new ArrayList<>();
        if (ffmpegStderr == null) {
            return out;
        }
        Matcher m = PTS_TIME.matcher(ffmpegStderr);
        while (m.find()) {
            try {
                double sec = Double.parseDouble(m.group(1));
                out.add((int) Math.round(sec * 1000));
            } catch (NumberFormatException ignored) {
                // 跳过异常数值
            }
        }
        return out;
    }

    /** 按最小时间间隔去重，并在超过 maxFrames 时均匀下采样，保留首尾覆盖整场会议 */
    static List<Integer> selectIndices(List<Integer> timestamps, int fileCount, int minIntervalMs, int maxFrames) {
        if (fileCount <= 0 || maxFrames <= 0) {
            return List.of();
        }
        List<Integer> dedup = new ArrayList<>();
        int lastTs = Integer.MIN_VALUE;
        for (int i = 0; i < fileCount; i++) {
            int ts = i < timestamps.size() ? timestamps.get(i) : i * minIntervalMs;
            if (dedup.isEmpty() || ts - lastTs >= minIntervalMs) {
                dedup.add(i);
                lastTs = ts;
            }
        }
        if (dedup.size() <= maxFrames) {
            return dedup;
        }
        List<Integer> sampled = new ArrayList<>(maxFrames);
        for (int i = 0; i < maxFrames; i++) {
            int pos = (int) Math.round((double) i * (dedup.size() - 1) / (maxFrames - 1));
            sampled.add(dedup.get(pos));
        }
        return sampled;
    }

    private static String runFfmpeg(List<String> cmd) throws IOException, InterruptedException {
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        byte[] output = p.getInputStream().readAllBytes();
        boolean ok = p.waitFor(5, TimeUnit.MINUTES);
        if (!ok) {
            p.destroyForcibly();
            throw new IllegalStateException("ffmpeg 抽帧超时");
        }
        String text = new String(output, StandardCharsets.UTF_8);
        if (p.exitValue() != 0) {
            throw new IllegalStateException("ffmpeg 抽帧失败（退出码 " + p.exitValue() + "）："
                    + text.substring(Math.max(0, text.length() - 300)));
        }
        return text;
    }

    private static List<Path> listJpgs(Path dir) throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(p -> p.getFileName().toString().endsWith(".jpg"))
                    .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                    .toList();
        }
    }

    public static void clearDir(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> s = Files.list(dir)) {
            for (Path p : s.toList()) {
                if (Files.isDirectory(p)) {
                    clearDir(p);
                }
                Files.deleteIfExists(p);
            }
        }
    }
}

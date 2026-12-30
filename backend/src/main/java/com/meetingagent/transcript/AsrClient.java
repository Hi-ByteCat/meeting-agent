package com.meetingagent.transcript;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import com.meetingagent.config.HttpClients;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.util.StringUtils;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 语音识别客户端：
 *   - 默认（app.asr.provider=local）：调用本地 Python FunASR 服务（支持热词、CAM++ 说话人与声纹中心）
 *   - 可选（app.asr.provider=openai）：调用兼容 OpenAI Whisper /v1/audio/transcriptions 的云端 ASR，
 *     无 NVIDIA 显卡的机器也能开箱运行完整会议链路。
 */
@Component
public class AsrClient {

    private final RestClient localClient;
    private final RestClient cloudClient;
    private final ObjectMapper objectMapper;
    private final String provider;
    private final String cloudBaseUrl;
    private final String cloudApiKey;
    private final String cloudModel;

    public AsrClient(String baseUrl, Duration readTimeout) {
        this(baseUrl, readTimeout, "local", "", "", "whisper-1", new ObjectMapper());
    }

    @Autowired
    public AsrClient(@Value("${app.asr.base-url}") String baseUrl,
                     @Value("${app.asr.timeout}") Duration readTimeout,
                     @Value("${app.asr.provider:local}") String provider,
                     @Value("${app.asr.cloud-base-url:https://api.openai.com}") String cloudBaseUrl,
                     @Value("${app.asr.cloud-api-key:}") String cloudApiKey,
                     @Value("${app.asr.cloud-model:whisper-1}") String cloudModel,
                     ObjectMapper objectMapper) {
        this.localClient = HttpClients.internal(baseUrl, readTimeout);
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(readTimeout);
        this.cloudClient = RestClient.builder().requestFactory(factory).build();
        this.objectMapper = objectMapper;
        this.provider = provider == null ? "local" : provider.trim().toLowerCase();
        this.cloudBaseUrl = trimSlash(cloudBaseUrl);
        this.cloudApiKey = cloudApiKey == null ? "" : cloudApiKey.trim();
        this.cloudModel = cloudModel == null ? "whisper-1" : cloudModel.trim();
    }

    /** Python 那边返回的字段是 snake_case（start_ms），用 @JsonNaming 自动对应到 Java 的驼峰 */
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record AsrSegment(int startMs, int endMs, Integer speaker, String text) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record SpeakerEmbedding(int speaker, List<Float> embedding) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record AsrResult(double durationSec, String text, List<AsrSegment> segments, double elapsedSec,
                            List<SpeakerEmbedding> speakerEmbeddings) {
        public AsrResult(double durationSec, String text, List<AsrSegment> segments, double elapsedSec) {
            this(durationSec, text, segments, elapsedSec, List.of());
        }
    }

    public record VoiceprintExtractResult(List<Float> embedding, int dim) {
    }

    /** @param speakerNum 参会人数，null 表示让模型自己估计 */
    public AsrResult transcribe(String absolutePath, String hotwords, Integer speakerNum) {
        if ("openai".equals(provider) || "cloud".equals(provider)) {
            return transcribeCloud(absolutePath, hotwords);
        }
        Map<String, Object> body = new HashMap<>();
        body.put("path", absolutePath);
        body.put("hotwords", hotwords == null ? "" : hotwords);
        body.put("speaker_num", speakerNum);
        try {
            return localClient.post()
                    .uri("/transcribe")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(AsrResult.class);
        } catch (RestClientResponseException e) {
            boolean retryable = e.getStatusCode().value() == 503;
            throw new AsrException("语音识别服务返回错误（HTTP " + e.getStatusCode().value() + "）："
                    + e.getResponseBodyAsString(), retryable, e);
        } catch (ResourceAccessException e) {
            throw new AsrException("无法连接语音识别服务，请确认 asr-service 已启动：" + e.getMessage(), true, e);
        }
    }

    /** 调用兼容 OpenAI Whisper /v1/audio/transcriptions 的云端接口（无显卡低配模式） */
    private AsrResult transcribeCloud(String absolutePath, String hotwords) {
        if (!StringUtils.hasText(cloudApiKey)) {
            throw new AsrException("已启用云端 ASR，但未配置 ASR_CLOUD_API_KEY", false, null);
        }
        long start = System.currentTimeMillis();
        String endpoint = cloudBaseUrl.endsWith("/v1")
                ? cloudBaseUrl + "/audio/transcriptions"
                : cloudBaseUrl + "/v1/audio/transcriptions";
        MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
        form.add("file", new FileSystemResource(Path.of(absolutePath)));
        form.add("model", cloudModel);
        form.add("response_format", "verbose_json");
        form.add("language", "zh");
        if (StringUtils.hasText(hotwords)) {
            form.add("prompt", hotwords);
        }
        try {
            String json = cloudClient.post()
                    .uri(endpoint)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + cloudApiKey)
                    .contentType(MediaType.MULTIPART_FORM_DATA)
                    .body(form)
                    .retrieve()
                    .body(String.class);
            double elapsedSec = (System.currentTimeMillis() - start) / 1000.0;
            return parseWhisperVerboseJson(json, elapsedSec);
        } catch (RestClientResponseException e) {
            int code = e.getStatusCode().value();
            boolean retryable = code == 429 || code >= 500;
            throw new AsrException("云端 ASR 返回错误（HTTP " + code + "）：" + e.getResponseBodyAsString(), retryable, e);
        } catch (ResourceAccessException e) {
            throw new AsrException("无法连接云端 ASR：" + e.getMessage(), true, e);
        }
    }

    public AsrResult parseWhisperVerboseJson(String json, double elapsedSec) {
        try {
            JsonNode root = objectMapper.readTree(json);
            String fullText = root.path("text").asText("");
            double duration = root.path("duration").asDouble(0.0);
            List<AsrSegment> segs = new ArrayList<>();
            JsonNode arr = root.path("segments");
            if (arr.isArray()) {
                for (JsonNode n : arr) {
                    int startMs = (int) Math.round(n.path("start").asDouble(0) * 1000);
                    int endMs = (int) Math.round(n.path("end").asDouble(0) * 1000);
                    String txt = n.path("text").asText("").trim();
                    if (!txt.isEmpty()) {
                        segs.add(new AsrSegment(startMs, Math.max(endMs, startMs + 200), 0, txt));
                    }
                }
            }
            if (segs.isEmpty() && StringUtils.hasText(fullText)) {
                segs.add(new AsrSegment(0, (int) Math.round(duration * 1000), 0, fullText.trim()));
            }
            return new AsrResult(duration, fullText, segs, elapsedSec, List.of());
        } catch (Exception e) {
            throw new AsrException("解析云端 ASR 响应失败：" + e.getMessage(), false, e);
        }
    }

    /** 调用本地 asr-service 的 /voiceprint/extract 提取单人音频样本的 CAM++ 声纹向量 */
    public List<Float> extractVoiceprint(String absolutePath) {
        try {
            VoiceprintExtractResult r = localClient.post()
                    .uri("/voiceprint/extract")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("path", absolutePath))
                    .retrieve()
                    .body(VoiceprintExtractResult.class);
            if (r == null || r.embedding() == null || r.embedding().isEmpty()) {
                throw new AsrException("声纹提取返回为空", false, null);
            }
            return r.embedding();
        } catch (RestClientResponseException e) {
            boolean retryable = e.getStatusCode().value() == 503;
            throw new AsrException("声纹提取失败（HTTP " + e.getStatusCode().value() + "）："
                    + e.getResponseBodyAsString(), retryable, e);
        } catch (ResourceAccessException e) {
            throw new AsrException("无法连接语音识别服务：" + e.getMessage(), true, e);
        }
    }

    private static String trimSlash(String s) {
        if (s == null) return "";
        String r = s.trim();
        while (r.endsWith("/")) r = r.substring(0, r.length() - 1);
        return r;
    }

    public static class AsrException extends RuntimeException {
        private final boolean retryable;

        public AsrException(String message, boolean retryable, Throwable cause) {
            super(message, cause);
            this.retryable = retryable;
        }

        public boolean isRetryable() {
            return retryable;
        }
    }
}

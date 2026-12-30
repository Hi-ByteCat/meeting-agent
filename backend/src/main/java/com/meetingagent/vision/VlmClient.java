package com.meetingagent.vision;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/**
 * 调用兼容 OpenAI Vision 协议的视觉大模型（如 Qwen-VL / GPT-4o-mini / GLM-4V）解析 PPT/共享屏幕关键帧。
 * 未配置 VLM_MODEL 时优雅跳过，不影响关键帧时间轴抽取。
 */
@Slf4j
@Component
public class VlmClient {

    private static final String PROMPT = """
            这是一张线上会议录屏的画面截图（可能是 PPT、架构图、表格、代码或参会者视频）。
            请用简体中文简洁提取画面中有价值的文字和信息（200 字以内）：
            1. 如果是 PPT / 文档 / 表格 / 架构图，准确提取标题、核心数字、关键结论或架构要素；
            2. 如果只是纯参会者头像/摄像头画面、黑屏或无信息量的过渡画面，直接回复“无实质文字内容”。
            不要编造画面中不存在的信息。
            """;

    private final RestClient http;
    private final ObjectMapper objectMapper;
    private final String baseUrl;
    private final String apiKey;
    private final String model;

    public VlmClient(ObjectMapper objectMapper,
                     @Value("${app.vision.vlm-base-url:${spring.ai.openai.base-url}}") String baseUrl,
                     @Value("${app.vision.vlm-api-key:${spring.ai.openai.api-key:}}") String apiKey,
                     @Value("${app.vision.vlm-model:}") String model) {
        this.objectMapper = objectMapper;
        this.baseUrl = trimSlash(baseUrl);
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.model = model == null ? "" : model.trim();
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(client);
        factory.setReadTimeout(Duration.ofSeconds(60));
        this.http = RestClient.builder().requestFactory(factory).build();
    }

    public boolean isConfigured() {
        return StringUtils.hasText(model) && StringUtils.hasText(apiKey) && !"未配置".equals(apiKey);
    }

    public String describe(Path imagePath) throws IOException {
        if (!isConfigured()) {
            return null;
        }
        String b64 = Base64.getEncoder().encodeToString(Files.readAllBytes(imagePath));
        String endpoint = baseUrl.endsWith("/v1") ? baseUrl + "/chat/completions" : baseUrl + "/v1/chat/completions";
        Map<String, Object> body = Map.of(
                "model", model,
                "temperature", 0.1,
                "max_tokens", 350,
                "messages", List.of(Map.of(
                        "role", "user",
                        "content", List.of(
                                Map.of("type", "text", "text", PROMPT),
                                Map.of("type", "image_url", "image_url", Map.of("url", "data:image/jpeg;base64," + b64))
                        )
                ))
        );
        String resp = http.post()
                .uri(endpoint)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(String.class);
        JsonNode root = objectMapper.readTree(resp);
        String text = root.path("choices").path(0).path("message").path("content").asText("").trim();
        if (!StringUtils.hasText(text) || text.contains("无实质文字内容")) {
            return null;
        }
        return text;
    }

    private static String trimSlash(String s) {
        if (s == null) {
            return "";
        }
        String r = s.trim();
        while (r.endsWith("/")) {
            r = r.substring(0, r.length() - 1);
        }
        return r;
    }
}

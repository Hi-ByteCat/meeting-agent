package com.meetingagent.reminder;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.meetingagent.common.BizException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 外部通知渠道（飞书 / 钉钉 / 企业微信 / 自定义 Webhook），解决提醒关闭浏览器后收不到的问题。
 */
@Slf4j
@Service
public class WebhookNotifier {

    private static final Set<String> PROVIDERS = Set.of("FEISHU", "DINGTALK", "WECOM", "CUSTOM");

    private final WebhookChannelMapper mapper;
    private final RestClient http;
    private final String defaultWebhookUrl;
    private final String defaultWebhookProvider;

    public WebhookNotifier(WebhookChannelMapper mapper,
                           @Value("${app.reminder.webhook-url:}") String defaultWebhookUrl,
                           @Value("${app.reminder.webhook-provider:CUSTOM}") String defaultWebhookProvider) {
        this.mapper = mapper;
        this.defaultWebhookUrl = defaultWebhookUrl == null ? "" : defaultWebhookUrl.trim();
        this.defaultWebhookProvider = defaultWebhookProvider == null ? "CUSTOM" : defaultWebhookProvider.trim().toUpperCase();
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(client);
        factory.setReadTimeout(Duration.ofSeconds(10));
        this.http = RestClient.builder().requestFactory(factory).build();
    }

    public record ChannelVO(Long id, String name, String provider, String url, boolean hasSecret,
                            boolean enabled, LocalDateTime createdAt, LocalDateTime updatedAt) {
        static ChannelVO from(WebhookChannel c) {
            return new ChannelVO(c.getId(), c.getName(), c.getProvider(), c.getUrl(),
                    StringUtils.hasText(c.getSecret()), Boolean.TRUE.equals(c.getEnabled()),
                    c.getCreatedAt(), c.getUpdatedAt());
        }
    }

    public List<ChannelVO> list() {
        return mapper.selectList(new LambdaQueryWrapper<WebhookChannel>().orderByDesc(WebhookChannel::getId))
                .stream().map(ChannelVO::from).toList();
    }

    public ChannelVO create(String name, String provider, String url, String secret) {
        validateUrl(url);
        String p = normalizeProvider(provider);
        if (!StringUtils.hasText(name) || name.trim().length() > 64) {
            throw BizException.badRequest("渠道名称不能为空且不超过 64 字");
        }
        WebhookChannel c = new WebhookChannel();
        c.setName(name.trim());
        c.setProvider(p);
        c.setUrl(url.trim());
        c.setSecret(StringUtils.hasText(secret) ? secret.trim() : null);
        c.setEnabled(true);
        mapper.insert(c);
        return ChannelVO.from(mapper.selectById(c.getId()));
    }

    public ChannelVO update(Long id, String name, String provider, String url, String secret, Boolean enabled) {
        WebhookChannel c = mapper.selectById(id);
        if (c == null) {
            throw BizException.notFound("通知渠道不存在：" + id);
        }
        if (name != null) {
            if (!StringUtils.hasText(name) || name.trim().length() > 64) {
                throw BizException.badRequest("渠道名称不能为空且不超过 64 字");
            }
            c.setName(name.trim());
        }
        if (provider != null) {
            c.setProvider(normalizeProvider(provider));
        }
        if (url != null) {
            validateUrl(url);
            c.setUrl(url.trim());
        }
        if (secret != null) {
            c.setSecret(StringUtils.hasText(secret) ? secret.trim() : null);
        }
        if (enabled != null) {
            c.setEnabled(enabled);
        }
        mapper.updateById(c);
        return ChannelVO.from(mapper.selectById(id));
    }

    public void delete(Long id) {
        if (mapper.deleteById(id) == 0) {
            throw BizException.notFound("通知渠道不存在：" + id);
        }
    }

    public void testChannel(Long id) {
        WebhookChannel c = mapper.selectById(id);
        if (c == null) {
            throw BizException.notFound("通知渠道不存在：" + id);
        }
        try {
            deliver(c.getProvider(), c.getUrl(), c.getSecret(), "会议助手测试通知",
                    "这是一条来自 Meeting Agent 的 Webhook 测试消息。",
                    LocalDateTime.now(ReminderService.ZONE).format(ReminderService.FORMAT));
        } catch (Exception e) {
            throw BizException.badRequest("Webhook 推送失败：" + e.getMessage());
        }
    }

    /** 推送到所有已启用的 Webhook 渠道（单个失败只记日志，不阻塞其它渠道） */
    public int dispatchReminder(ReminderService.ReminderVO reminder) {
        int sent = 0;
        List<WebhookChannel> channels = mapper.selectList(new LambdaQueryWrapper<WebhookChannel>()
                .eq(WebhookChannel::getEnabled, true));
        for (WebhookChannel c : channels) {
            try {
                deliver(c.getProvider(), c.getUrl(), c.getSecret(), "⏰ 会议助手提醒",
                        reminder.content(), reminder.remindAt());
                sent++;
            } catch (Exception e) {
                log.warn("Webhook 渠道 [{}] 推送提醒 {} 失败：{}", c.getName(), reminder.id(), e.getMessage());
            }
        }
        if (StringUtils.hasText(defaultWebhookUrl)) {
            try {
                deliver(defaultWebhookProvider, defaultWebhookUrl, null, "⏰ 会议助手提醒",
                        reminder.content(), reminder.remindAt());
                sent++;
            } catch (Exception e) {
                log.warn("默认 Webhook 推送提醒 {} 失败：{}", reminder.id(), e.getMessage());
            }
        }
        return sent;
    }

    void deliver(String provider, String url, String secret, String title, String content, String remindAt) {
        String p = normalizeProvider(provider);
        String targetUrl = url;
        long nowSec = System.currentTimeMillis() / 1000;
        long nowMs = System.currentTimeMillis();
        Map<String, Object> body = buildPayload(p, title, content, remindAt, secret, nowSec);
        if ("DINGTALK".equals(p) && StringUtils.hasText(secret)) {
            String sign = signDingTalk(nowMs, secret);
            String sep = targetUrl.contains("?") ? "&" : "?";
            targetUrl = targetUrl + sep + "timestamp=" + nowMs + "&sign="
                    + URLEncoder.encode(sign, StandardCharsets.UTF_8);
        }
        http.post()
                .uri(targetUrl)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .toBodilessEntity();
    }

    static Map<String, Object> buildPayload(String provider, String title, String content, String remindAt,
                                            String secret, long epochSec) {
        String text = title + "\n" + content + (StringUtils.hasText(remindAt) ? "\n时间：" + remindAt : "");
        return switch (provider) {
            case "FEISHU" -> {
                Map<String, Object> m = new LinkedHashMap<>();
                if (StringUtils.hasText(secret)) {
                    m.put("timestamp", String.valueOf(epochSec));
                    m.put("sign", signFeishu(epochSec, secret));
                }
                m.put("msg_type", "text");
                m.put("content", Map.of("text", text));
                yield m;
            }
            case "DINGTALK", "WECOM" -> Map.of("msgtype", "text", "text", Map.of("content", text));
            default -> Map.of(
                    "event", "reminder",
                    "title", title,
                    "content", content,
                    "remindAt", remindAt == null ? "" : remindAt
            );
        };
    }

    static String signFeishu(long timestampSec, String secret) {
        try {
            String stringToSign = timestampSec + "\n" + secret;
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(stringToSign.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] signData = mac.doFinal(new byte[]{});
            return Base64.getEncoder().encodeToString(signData);
        } catch (Exception e) {
            throw new IllegalStateException("飞书签名计算失败", e);
        }
    }

    static String signDingTalk(long timestampMs, String secret) {
        try {
            String stringToSign = timestampMs + "\n" + secret;
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] signData = mac.doFinal(stringToSign.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(signData);
        } catch (Exception e) {
            throw new IllegalStateException("钉钉签名计算失败", e);
        }
    }

    private static String normalizeProvider(String provider) {
        String p = provider == null ? "" : provider.trim().toUpperCase();
        if (!PROVIDERS.contains(p)) {
            throw BizException.badRequest("不支持的通知渠道类型：" + provider + "（可选 FEISHU / DINGTALK / WECOM / CUSTOM）");
        }
        return p;
    }

    private static void validateUrl(String url) {
        if (!StringUtils.hasText(url) || url.trim().length() > 500) {
            throw BizException.badRequest("Webhook URL 不能为空且不超过 500 字符");
        }
        String u = url.trim().toLowerCase();
        if (!u.startsWith("http://") && !u.startsWith("https://")) {
            throw BizException.badRequest("Webhook URL 必须以 http:// 或 https:// 开头");
        }
    }
}

package com.meetingagent.config;

import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;

/** 调用内部 Python 服务（asr-service、embed-service）的 HTTP 客户端 */
public final class HttpClients {

    private HttpClients() {
    }

    /**
     * 踩坑记录：JDK HttpClient 默认先尝试 HTTP/2（明文时发 Upgrade: h2c 请求头），
     * Python 的 uvicorn 不支持这种升级，结果 POST 的请求体被丢掉，对方报 422"缺少 body"。
     * 内部服务之间直接用 HTTP/1.1。
     *
     * 超时分开设置：连接超时短（服务没启动时尽快失败），读取超时按接口耗时定。
     */
    public static RestClient internal(String baseUrl, Duration readTimeout) {
        HttpClient http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .version(HttpClient.Version.HTTP_1_1)
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(readTimeout);
        return RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
    }
}

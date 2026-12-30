package com.meetingagent.rag;

import com.meetingagent.config.HttpClients;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 调用 embed-service：文本向量化、重排序 */
@Component
public class EmbedClient {

    /** 一次最多送多少条去向量化（服务端也有上限 256） */
    private static final int BATCH = 64;

    private final RestClient client;

    public EmbedClient(@Value("${app.rag.embed-url}") String baseUrl) {
        this.client = HttpClients.internal(baseUrl, Duration.ofMinutes(2));
    }

    record EmbedResponse(List<List<Float>> vectors, int dim) {
    }

    record RerankResponse(List<Double> scores) {
    }

    /** 文档向量化（建索引时用），自动分批 */
    public List<List<Float>> embedDocuments(List<String> texts) {
        List<List<Float>> all = new ArrayList<>(texts.size());
        for (int i = 0; i < texts.size(); i += BATCH) {
            all.addAll(embed(texts.subList(i, Math.min(i + BATCH, texts.size())), false));
        }
        return all;
    }

    /** 问题向量化（检索时用）：bge 模型给问题加检索指令，文档不加，所以要区分 */
    public List<Float> embedQuery(String query) {
        return embed(List.of(query), true).get(0);
    }

    private List<List<Float>> embed(List<String> texts, boolean isQuery) {
        EmbedResponse r = client.post().uri("/embed").contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("texts", texts, "is_query", isQuery))
                .retrieve().body(EmbedResponse.class);
        if (r == null || r.vectors().size() != texts.size()) {
            throw new IllegalStateException("向量化服务返回的结果数量不对");
        }
        return r.vectors();
    }

    /** 返回每篇文档和问题的相关度（0~1），顺序和 docs 一致 */
    public List<Double> rerank(String query, List<String> docs) {
        if (docs.isEmpty()) {
            return List.of();
        }
        RerankResponse r = client.post().uri("/rerank").contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("query", query, "docs", docs))
                .retrieve().body(RerankResponse.class);
        if (r == null || r.scores().size() != docs.size()) {
            throw new IllegalStateException("重排序服务返回的结果数量不对");
        }
        return r.scores();
    }
}

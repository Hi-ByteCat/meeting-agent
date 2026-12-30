package com.meetingagent.rag;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.FieldValue;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import co.elastic.clients.elasticsearch.core.search.Hit;
import com.meetingagent.meeting.MeetingMapper;
import com.meetingagent.meeting.MeetingService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClientException;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 混合检索。
 *
 * 为什么要"混合"（面试高频）：
 *   - BM25（关键词）：擅长精确匹配人名、数字、专有名词，比如"50 元"、"抖音"；但不懂同义词，"预算"搜不到"成本"
 *   - 向量（语义）：懂意思相近，"花多少钱"能找到"成本控制在五十以内"；但对精确词、数字反而不敏感
 *   两路各取 Top N，用 RRF 合并，取长补短；最后用重排序模型精排。
 *
 * RRF（Reciprocal Rank Fusion，倒数排名融合）：score = Σ 1 / (k + 排名)。
 * 只看排名不看原始分数——BM25 分数可能是 15.3，向量相似度是 0.82，量纲不同没法直接相加，用排名就避开了这个问题。
 * k 一般取 60，作用是削弱"排第 1 和排第 2"之间的差距，让两路结果更公平地融合。
 */
@Slf4j
@Service
public class RagSearchService {

    public enum Mode { BM25, VECTOR, HYBRID, HYBRID_RERANK }

    /**
     * 一条检索结果。score：BM25 模式是 ES 分数，向量模式是相似度，混合模式是 RRF 分数，精排后是 0~1 的相关度。
     * reranked：score 是否为精排分数（只有精排分数才能和拒答阈值比较）
     */
    public record SearchHit(String id, RagDocument doc, double score, boolean reranked) {
        public SearchHit(String id, RagDocument doc, double score) {
            this(id, doc, score, false);
        }
    }

    public record MetadataFilter(String project, String tag, LocalDate fromDate, LocalDate toDate) {
        public static final MetadataFilter EMPTY = new MetadataFilter(null, null, null, null);

        public boolean isEmpty() {
            return !StringUtils.hasText(project) && !StringUtils.hasText(tag) && fromDate == null && toDate == null;
        }
    }

    private final ElasticsearchClient es;
    private final EmbedClient embedClient;
    private final MeetingMapper meetingMapper;
    private final String index;
    private final int recallSize;
    private final int rrfK;

    public RagSearchService(ElasticsearchClient es, EmbedClient embedClient, MeetingMapper meetingMapper,
                            @Value("${app.rag.index}") String index,
                            @Value("${app.rag.recall-size}") int recallSize,
                            @Value("${app.rag.rrf-k}") int rrfK) {
        this.es = es;
        this.embedClient = embedClient;
        this.meetingMapper = meetingMapper;
        this.index = index;
        this.recallSize = recallSize;
        this.rrfK = rrfK;
    }

    public List<SearchHit> search(String query, Long meetingId, Mode mode, int topK) {
        return search(query, meetingId, MetadataFilter.EMPTY, mode, topK);
    }

    public List<SearchHit> search(String query, Long meetingId, MetadataFilter meta, Mode mode, int topK) {
        try {
            List<Query> filters = buildFilters(meetingId, meta);
            if (filters == null) {
                return List.of();
            }
            List<SearchHit> result = switch (mode) {
                case BM25 -> bm25(query, filters, recallSize);
                case VECTOR -> vector(query, filters, recallSize);
                case HYBRID -> hybrid(query, filters);
                case HYBRID_RERANK -> rerankOrFallback(query, hybrid(query, filters));
            };
            return result.subList(0, Math.min(topK, result.size()));
        } catch (IOException e) {
            throw new UncheckedIOException("检索失败：" + e.getMessage(), e);
        }
    }

    /** 返回 null 表示元数据过滤条件没有匹配到任何会议，可以直接短路返回空结果 */
    private List<Query> buildFilters(Long meetingId, MetadataFilter meta) {
        if (meetingId != null) {
            if (meta != null && !meta.isEmpty()) {
                List<Long> allowed = resolveMeetingIds(meta);
                if (!allowed.contains(meetingId)) {
                    return null;
                }
            }
            return List.of(Query.of(q -> q.term(t -> t.field("meeting_id").value(meetingId))));
        }
        if (meta == null || meta.isEmpty()) {
            return List.of();
        }
        List<Long> allowed = resolveMeetingIds(meta);
        if (allowed.isEmpty()) {
            return null;
        }
        List<FieldValue> values = allowed.stream().map(FieldValue::of).toList();
        return List.of(Query.of(q -> q.terms(t -> t.field("meeting_id").terms(tv -> tv.value(values)))));
    }

    private List<Long> resolveMeetingIds(MetadataFilter meta) {
        return meetingMapper.selectList(
                        MeetingService.buildFilterQuery(null, meta.project(), meta.tag(), meta.fromDate(), meta.toDate())
                                .select(com.meetingagent.meeting.Meeting::getId))
                .stream().map(com.meetingagent.meeting.Meeting::getId).toList();
    }

    /**
     * 降级（面试常问"依赖的服务挂了怎么办"）：向量服务不可用时只用 BM25，问答功能照常可用，只是效果差一点；
     * 而不是整个功能报错。ES 本身挂了就没法降级了，直接报错。
     */
    private List<SearchHit> hybrid(String query, List<Query> filters) throws IOException {
        List<SearchHit> keyword = bm25(query, filters, recallSize);
        try {
            return rrf(List.of(keyword, vector(query, filters, recallSize)), rrfK);
        } catch (RestClientException | IllegalStateException e) {
            log.warn("向量检索不可用，降级为只用 BM25：{}", e.getMessage());
            return keyword;
        }
    }

    /**
     * 重排序失败时退回融合后的顺序。注意分数含义变了（不再是 0~1 的相关度），
     * 所以标记 reranked=false，问答那边据此跳过拒答阈值判断。
     */
    private List<SearchHit> rerankOrFallback(String query, List<SearchHit> candidates) {
        try {
            return rerank(query, candidates);
        } catch (RestClientException | IllegalStateException e) {
            log.warn("重排序不可用，降级为融合排序：{}", e.getMessage());
            return candidates.stream().map(h -> new SearchHit(h.id(), h.doc(), h.score(), false)).toList();
        }
    }

    private List<SearchHit> bm25(String query, List<Query> filters, int size) throws IOException {
        SearchResponse<RagDocument> r = es.search(s -> s.index(index).size(size)
                        .source(src -> src.filter(f -> f.excludes("vector")))
                        .query(q -> q.bool(b -> b.filter(filters)
                                .must(m -> m.match(mt -> mt.field("text").query(query))))),
                RagDocument.class);
        return toHits(r);
    }

    private List<SearchHit> vector(String query, List<Query> filters, int size) throws IOException {
        List<Float> qv = embedClient.embedQuery(query);
        SearchResponse<RagDocument> r = es.search(s -> s.index(index).size(size)
                        .source(src -> src.filter(f -> f.excludes("vector")))
                        // HNSW 近似最近邻：在 num_candidates 个候选里找最近的 k 个，候选越多越准、越慢
                        .knn(k -> k.field("vector").queryVector(qv).k(size).numCandidates(size * 5).filter(filters)),
                RagDocument.class);
        return toHits(r);
    }

    private static List<SearchHit> toHits(SearchResponse<RagDocument> r) {
        List<SearchHit> hits = new ArrayList<>();
        for (Hit<RagDocument> h : r.hits().hits()) {
            hits.add(new SearchHit(h.id(), h.source(), h.score() == null ? 0 : h.score()));
        }
        return hits;
    }

    /** RRF 融合多路结果（按 id 合并，同一文档在多路里都出现会累加得分） */
    static List<SearchHit> rrf(List<List<SearchHit>> rankings, int k) {
        Map<String, Double> scores = new HashMap<>();
        Map<String, RagDocument> docs = new LinkedHashMap<>();
        for (List<SearchHit> ranking : rankings) {
            for (int i = 0; i < ranking.size(); i++) {
                SearchHit h = ranking.get(i);
                scores.merge(h.id(), 1.0 / (k + i + 1), Double::sum);
                docs.putIfAbsent(h.id(), h.doc());
            }
        }
        return docs.keySet().stream()
                .map(id -> new SearchHit(id, docs.get(id), scores.get(id)))
                .sorted(Comparator.comparingDouble(SearchHit::score).reversed())
                .toList();
    }

    /** 重排序：交叉编码模型逐条判断"问题-片段"的相关度，按相关度重新排 */
    private List<SearchHit> rerank(String query, List<SearchHit> candidates) {
        List<SearchHit> top = candidates.subList(0, Math.min(recallSize, candidates.size()));
        List<Double> scores = embedClient.rerank(query, top.stream().map(h -> h.doc().contextualText()).toList());
        List<SearchHit> reranked = new ArrayList<>();
        for (int i = 0; i < top.size(); i++) {
            reranked.add(new SearchHit(top.get(i).id(), top.get(i).doc(), scores.get(i), true));
        }
        reranked.sort(Comparator.comparingDouble(SearchHit::score).reversed());
        return reranked;
    }
}

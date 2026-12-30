package com.meetingagent.rag;

import com.meetingagent.rag.RagSearchService.MetadataFilter;
import com.meetingagent.rag.RagSearchService.Mode;
import com.meetingagent.rag.RagSearchService.SearchHit;
import com.meetingagent.speaker.SpeakerService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 基于会议记录的问答（RAG = 检索增强生成）：先检索相关片段，再让大模型只根据这些片段回答。
 *
 * 防幻觉的三道关：
 *   1. 拒答阈值：精排后最相关的片段分数都很低，说明会议里根本没聊过这件事，直接回答"没找到"，不调用大模型
 *   2. 提示词约束：只能用片段里的信息，每个事实标注 [编号]
 *   3. 引用校验：回答里出现的 [编号] 超出片段范围的，说明是编的，从引用列表里去掉
 */
@Slf4j
@Service
public class RagChatService {

    static final String NOT_FOUND = "会议记录中没有找到相关内容。";

    static final String SYSTEM = """
            你是会议知识库助手，根据用户提供的会议片段回答问题。
            要求：
            1. 只能使用片段中的信息，不要用常识或猜测补充。片段里没有答案时，直接回答"会议记录中没有找到相关内容。"
            2. 每个关键事实后面用 [编号] 标注出处，例如：赠品价值控制在 50 元以内[2]。
            3. 片段来自语音识别，可能有错别字，请按上下文理解；"转写原文"比"纪要"更可靠，两者冲突时以原文为准。
            4. 涉及多场会议时，说明分别是哪场会议的内容。
            5. 回答简洁，用简体中文，不要复述问题。
            """;

    private static final OpenAiChatOptions OPTIONS = OpenAiChatOptions.builder().temperature(0.2).build();
    private static final Pattern CITE = Pattern.compile("\\[(\\d+)]");

    private final RagSearchService searchService;
    private final SpeakerService speakerService;
    private final ChatClient chatClient;
    private final int topK;
    private final double minScore;

    public RagChatService(RagSearchService searchService, SpeakerService speakerService, ChatClient chatClient,
                          @Value("${app.rag.top-k}") int topK,
                          @Value("${app.rag.min-score}") double minScore) {
        this.searchService = searchService;
        this.speakerService = speakerService;
        this.chatClient = chatClient;
        this.topK = topK;
        this.minScore = minScore;
    }

    public record Citation(int index, Long meetingId, String meetingTitle, String kind, Integer startMs,
                           List<Integer> speakers, List<String> speakerNames, String text, double score) {
    }

    /** cited：回答里实际引用了的片段编号（已过滤掉越界编号） */
    public record Answer(String answer, boolean found, List<Citation> citations, List<Integer> cited) {
    }

    public Answer ask(String question, Long meetingId) {
        return ask(question, meetingId, MetadataFilter.EMPTY);
    }

    public Answer ask(String question, Long meetingId, MetadataFilter filter) {
        List<Citation> citations = retrieve(question, meetingId, filter);
        if (citations.isEmpty()) {
            return new Answer(NOT_FOUND, false, List.of(), List.of());
        }
        String answer = chatClient.prompt().system(SYSTEM).user(userPrompt(question, citations))
                .options(OPTIONS).call().content();
        List<Integer> cited = citedIndices(answer, citations.size());
        if (isRefusal(answer, cited)) {
            // 检索过了阈值，但大模型看完片段判断"没有答案"（第二道关）。
            // found 要反映最终结论，否则前端会给一句"没找到"配上一排出处
            return new Answer(NOT_FOUND, false, List.of(), List.of());
        }
        return new Answer(answer, true, citations, cited);
    }

    /**
     * 大模型的回答是不是拒答：就是那句固定拒答语，或者没引用任何片段且说了"没有找到"。
     * 开头说"没有找到"但仍引用片段给出了相关信息的（比如"没找到计算方法，只提到三倍工资[2]"），算作回答
     */
    static boolean isRefusal(String answer, List<Integer> cited) {
        if (answer == null || answer.isBlank()) {
            return true;
        }
        return answer.strip().equals(NOT_FOUND) || (cited.isEmpty() && answer.contains("没有找到"));
    }

    /**
     * 流式回答：先推一条 citations 事件（前端先把出处列出来），再逐字推回答，最后 done。
     * 注意：流式时要等回答全部出来才知道大模型是不是拒答了，前端收到 done 后如果全文是拒答语，应隐藏出处。
     * 检索要调 ES 和向量服务，是阻塞操作，放到 boundedElastic 线程池执行，不占用响应式的事件循环线程。
     */
    public Flux<ServerSentEvent<Object>> askStream(String question, Long meetingId) {
        return askStream(question, meetingId, MetadataFilter.EMPTY);
    }

    public Flux<ServerSentEvent<Object>> askStream(String question, Long meetingId, MetadataFilter filter) {
        return Flux.defer(() -> {
                    List<Citation> citations = retrieve(question, meetingId, filter);
                    Flux<ServerSentEvent<Object>> head = Flux.just(
                            ServerSentEvent.builder((Object) citations).event("citations").build());
                    Flux<ServerSentEvent<Object>> body = citations.isEmpty()
                            ? Flux.just(ServerSentEvent.builder((Object) NOT_FOUND).build())
                            : chatClient.prompt().system(SYSTEM).user(userPrompt(question, citations))
                            .options(OPTIONS).stream().content()
                            .map(chunk -> ServerSentEvent.builder((Object) chunk).build());
                    return head.concatWith(body);
                })
                .subscribeOn(Schedulers.boundedElastic())
                .onErrorResume(e -> Flux.just(
                        ServerSentEvent.builder((Object) ("[错误] " + e.getMessage())).event("error").build()))
                .concatWith(Flux.just(ServerSentEvent.builder((Object) "[DONE]").event("done").build()));
    }

    public List<Citation> retrieve(String question, Long meetingId) {
        return retrieve(question, meetingId, MetadataFilter.EMPTY);
    }

    /** 检索 + 拒答阈值（重排序服务降级时没有精排分数，跳过阈值，只靠大模型判断） */
    public List<Citation> retrieve(String question, Long meetingId, MetadataFilter filter) {
        List<SearchHit> hits = searchService.search(question, meetingId, filter, Mode.HYBRID_RERANK, topK);
        if (hits.isEmpty() || (hits.get(0).reranked() && hits.get(0).score() < minScore)) {
            log.info("问题未命中（最高分 {}）：{}", hits.isEmpty() ? "无" : String.format("%.3f", hits.get(0).score()),
                    question);
            return List.of();
        }
        Set<Long> meetingIds = hits.stream().map(h -> h.doc().meetingId()).filter(java.util.Objects::nonNull)
                .collect(Collectors.toSet());
        Map<Long, Map<Integer, String>> allNames = speakerService.nameMaps(meetingIds);
        List<Citation> citations = new ArrayList<>();
        for (int i = 0; i < hits.size(); i++) {
            RagDocument d = hits.get(i).doc();
            Map<Integer, String> names = allNames.getOrDefault(d.meetingId(), Map.of());
            List<String> speakerNames = d.speakers() == null ? List.of()
                    : d.speakers().stream().map(sp -> SpeakerService.resolveName(sp, names)).toList();
            citations.add(new Citation(i + 1, d.meetingId(), d.meetingTitle(), d.kind(), d.startMs(),
                    d.speakers(), speakerNames, d.text(), hits.get(i).score()));
        }
        return citations;
    }

    static String userPrompt(String question, List<Citation> citations) {
        StringBuilder sb = new StringBuilder("会议片段：\n\n");
        for (Citation c : citations) {
            sb.append('[').append(c.index()).append("] 《").append(c.meetingTitle()).append("》 ");
            if (c.startMs() != null) {
                int sec = c.startMs() / 1000;
                sb.append(String.format("%02d:%02d ", sec / 60, sec % 60));
            }
            sb.append(switch (c.kind()) {
                case RagDocument.TOPIC -> "（纪要·议题）";
                case RagDocument.TODO -> "（纪要·待办）";
                case RagDocument.KEYFRAME -> "（屏幕画面/PPT）";
                default -> "（转写原文）";
            }).append('\n').append(c.text()).append("\n\n");
        }
        return sb.append("问题：").append(question).toString();
    }

    /** 提取回答里的 [n]，只保留 1..max 范围内的 */
    static List<Integer> citedIndices(String answer, int max) {
        TreeSet<Integer> set = new TreeSet<>();
        Matcher m = CITE.matcher(answer == null ? "" : answer);
        while (m.find()) {
            int n = Integer.parseInt(m.group(1));
            if (n >= 1 && n <= max) {
                set.add(n);
            }
        }
        return List.copyOf(set);
    }
}

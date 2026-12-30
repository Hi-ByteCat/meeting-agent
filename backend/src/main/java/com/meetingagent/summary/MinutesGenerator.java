package com.meetingagent.summary;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.meetingagent.summary.MeetingMinutes.Todo;
import com.meetingagent.summary.MeetingMinutes.Topic;
import com.meetingagent.summary.TranscriptChunker.Chunk;
import com.meetingagent.transcript.TranscriptSegment;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ResponseEntity;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.ResponseFormat;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 用大模型生成会议纪要。
 *
 * 长会议怎么办（面试高频）：转写稿太长时，一次塞给模型会超出上下文窗口，而且越长越容易漏信息。
 * 这里用 Map-Reduce：
 *   Map：切成多段，每段单独总结（各段互不依赖，可以并行）
 *   Reduce：把各段的纪要再交给模型合并、去重，得到整场会议的纪要
 * 短会议（不超过一段）直接一次生成，省一次调用。
 */
@Slf4j
@Component
public class MinutesGenerator {

    static final String MAP_SYSTEM = """
            你是专业的会议纪要助手。用户会给你一场会议（或其中一段）的语音识别转写稿，
            每行格式为：[#句子编号 时间 说话人] 内容。请整理成会议纪要。

            要求：
            1. 转写稿由语音识别生成，有错别字、重复和口头语（嗯、啊、那个），请结合上下文理解原意；
               但不得编造转写稿里没有的信息。
            2. 议题按主题归纳，一般 3 到 8 个：围绕同一主题的多个小问题（如社保的缴费基数、报销、异地转移）
               合并成一个议题，在要点里分别说明。
            3. 议题和待办都要在 refs 里给出依据的句子编号（# 后面的数字），只能使用转写稿里出现过的编号。
            4. 待办只收录有人承诺或被明确分配、具体可执行的行动项；讨论中的观点、建议、客套话不算待办。
               每条待办必须写清【具体做什么 + 明确对象/范围】，让没参会的人看待办列表也能一眼看懂
               （例如不要只写"尽快提交方案"，应写明"提交各部门新办公区选址与工位需求方案"）。
               表述不同但目标相同的待办合并成一条；如果会议本身只是纯讨论/咨询、没有明确行动项，todos 可以为空数组 []。
            5. 负责人：优先填对话中提到的姓名、部门或角色（如"张三""行政部""各部门负责人"），其次用承诺去做的说话人标签（如"说话人1"）；实在无法判断才填 null。
            6. 截止时间：只有原话里针对这件事说了时间才填（照原话，如"下周五"）；
               不要把"下次开会时间"之类的整体安排套到每一条待办上，没说就填 null。
            7. 用简体中文输出 JSON。
            """;

    static final String REDUCE_SYSTEM = """
            你是专业的会议纪要助手。用户会给你同一场会议按时间顺序分段整理出的多份纪要（JSON），
            请合并成一份完整的会议纪要。

            要求：
            1. 按主题重新归纳议题，而不是按分段罗列：同一主题在不同段里反复讨论的，必须合并成一个议题。
               整场会议的议题一般 3 到 8 个；合并后的 refs 从各部分 refs 中选最关键的 1 到 3 个。
            2. 待办按"要达成的目标"去重：表述不同但目标相同的（如"确定大V人选"和"查看大V档期并确定人选"）
               合并成一条，保留信息最完整的负责人和截止时间；分段纪要里没有的截止时间不要补；
               确保每条待办表述具体清晰、不空泛（包含具体事项与对象），去掉没有实质行动的泛泛之谈。
            3. overview 概括整场会议，而不是只概括某一段。
            4. 不得添加分段纪要里没有的信息，不得编造 refs。
            5. 用简体中文输出 JSON。
            """;

    /** 纪要要求稳定、少发挥，温度调低；JSON 模式让模型必须输出合法 JSON，减少解析失败 */
    private static final OpenAiChatOptions OPTIONS = OpenAiChatOptions.builder()
            .temperature(0.3)
            .responseFormat(ResponseFormat.builder().type(ResponseFormat.Type.JSON_OBJECT).build())
            .build();

    private final ChatClient chatClient;
    private final ObjectMapper objectMapper;
    private final int chunkChars;
    /**
     * 限制同时请求大模型的数量（整个应用共享）：大模型 API 有并发和速率限制，
     * 不加限制的话，几个长会议同时 Map 就会触发 429 限流
     */
    private final Semaphore llmPermits;

    public MinutesGenerator(ChatClient chatClient, ObjectMapper objectMapper,
                            @Value("${app.summary.chunk-chars}") int chunkChars,
                            @Value("${app.summary.max-parallel}") int maxParallel) {
        this.chatClient = chatClient;
        this.objectMapper = objectMapper;
        this.chunkChars = chunkChars;
        this.llmPermits = new Semaphore(maxParallel);
    }

    public interface ProgressListener {
        void onProgress(String stage, String message);
    }

    public record Result(MeetingMinutes minutes, int chunks, long promptTokens, long completionTokens,
                         String model, int invalidRefs) {
    }

    /** 统计 token 用量（多段并行调用，用原子类累加） */
    private static final class Stats {
        final AtomicLong prompt = new AtomicLong();
        final AtomicLong completion = new AtomicLong();
        final AtomicInteger invalidRefs = new AtomicInteger();
        volatile String model;
    }

    public Result generate(String title, List<TranscriptSegment> segments, ProgressListener progress)
            throws InterruptedException {
        return generate(title, segments, Map.of(), progress);
    }

    public Result generate(String title, List<TranscriptSegment> segments, Map<Integer, String> speakerNames,
                           ProgressListener progress)
            throws InterruptedException {
        return generate(title, segments, speakerNames, null, null, progress);
    }

    public Result generate(String title, List<TranscriptSegment> segments, Map<Integer, String> speakerNames,
                           String visualNotes, String extraInstruction, ProgressListener progress)
            throws InterruptedException {
        List<Chunk> chunks = TranscriptChunker.split(segments, chunkChars, speakerNames);
        if (chunks.isEmpty()) {
            throw new IllegalStateException("转写结果里没有有效内容，无法生成纪要");
        }
        int minSeq = chunks.get(0).fromSeq(), maxSeq = chunks.get(chunks.size() - 1).toSeq();
        Stats stats = new Stats();
        String mapSystem = StringUtils.hasText(extraInstruction) ? MAP_SYSTEM + "\n额外模板要求：\n" + extraInstruction : MAP_SYSTEM;
        String reduceSystem = StringUtils.hasText(extraInstruction) ? REDUCE_SYSTEM + "\n额外模板要求：\n" + extraInstruction : REDUCE_SYSTEM;

        MeetingMinutes minutes;
        if (chunks.size() == 1) {
            progress.onProgress("GENERATING", "正在生成纪要");
            minutes = call(mapSystem, mapPrompt(title, chunks.get(0), 1, 1, visualNotes), stats);
        } else {
            List<MeetingMinutes> partials = map(title, chunks, mapSystem, visualNotes, stats, progress);
            progress.onProgress("REDUCE", "正在合并 " + chunks.size() + " 段纪要");
            minutes = call(reduceSystem, reducePrompt(title, chunks, partials, visualNotes), stats);
        }
        minutes = sanitize(minutes, minSeq, maxSeq, stats.invalidRefs);
        return new Result(minutes, chunks.size(), stats.prompt.get(), stats.completion.get(),
                stats.model, stats.invalidRefs.get());
    }

    /**
     * Map 阶段：每段一个虚拟线程（Java 21）并行调用大模型。
     *
     * 为什么用虚拟线程？调用大模型是典型的 IO 等待（一次十几秒都在等网络），
     * 虚拟线程等待时不占用操作系统线程，开几百个也很便宜。
     * 为什么不把子任务提交到外层的 summary 线程池？外层线程在等子任务完成，子任务又在排队等外层线程，
     * 池子满了就互相等待——这就是经典的"线程池嵌套提交导致死锁"。
     */
    private List<MeetingMinutes> map(String title, List<Chunk> chunks, String mapSystem, String visualNotes,
                                     Stats stats, ProgressListener progress)
            throws InterruptedException {
        int n = chunks.size();
        progress.onProgress("MAP", "会议较长，分 " + n + " 段并行总结");
        AtomicInteger done = new AtomicInteger();
        try (ExecutorService vt = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<MeetingMinutes>> futures = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                Chunk c = chunks.get(i);
                int idx = i + 1;
                futures.add(vt.submit(() -> {
                    MeetingMinutes m = call(mapSystem, mapPrompt(title, c, idx, n, visualNotes), stats);
                    progress.onProgress("MAP", "第 " + done.incrementAndGet() + "/" + n + " 段完成");
                    // 每段先按本段的编号范围过滤一次，避免把编造的引用带进合并阶段
                    return sanitize(m, c.fromSeq(), c.toSeq(), stats.invalidRefs);
                }));
            }
            List<MeetingMinutes> results = new ArrayList<>();
            for (Future<MeetingMinutes> f : futures) {
                try {
                    results.add(f.get());
                } catch (ExecutionException e) {
                    throw e.getCause() instanceof RuntimeException re ? re : new IllegalStateException(e.getCause());
                }
            }
            return results;
        }
    }

    /**
     * 调用一次大模型并解析成 MeetingMinutes。
     * 网络错误、429 限流由 Spring AI 内置的重试处理（spring.ai.retry）；
     * 这里只额外处理"返回的 JSON 解析失败"：再请求一次，模型输出有随机性，第二次通常就好了。
     */
    private MeetingMinutes call(String system, String user, Stats stats) throws InterruptedException {
        llmPermits.acquire();
        try {
            for (int attempt = 1; ; attempt++) {
                try {
                    ResponseEntity<ChatResponse, MeetingMinutes> r = chatClient.prompt()
                            .system(system)
                            .user(user)
                            .options(OPTIONS)
                            .call()
                            .responseEntity(MeetingMinutes.class);
                    record(r.response(), stats);
                    if (r.entity() == null) {
                        throw new IllegalStateException("大模型返回内容为空");
                    }
                    return r.entity();
                } catch (RuntimeException e) {
                    if (attempt >= 2 || !isParseError(e)) {
                        throw e;
                    }
                    log.warn("纪要 JSON 解析失败，重新生成：{}", e.getMessage());
                }
            }
        } finally {
            llmPermits.release();
        }
    }

    private static void record(ChatResponse response, Stats stats) {
        if (response == null || response.getMetadata() == null) {
            return;
        }
        Usage usage = response.getMetadata().getUsage();
        if (usage != null) {
            stats.prompt.addAndGet(usage.getPromptTokens() == null ? 0 : usage.getPromptTokens());
            stats.completion.addAndGet(usage.getCompletionTokens() == null ? 0 : usage.getCompletionTokens());
        }
        stats.model = response.getMetadata().getModel();
    }

    private static boolean isParseError(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof JsonProcessingException) {
                return true;
            }
        }
        return false;
    }

    static String mapPrompt(String title, Chunk c, int idx, int total) {
        return mapPrompt(title, c, idx, total, null);
    }

    static String mapPrompt(String title, Chunk c, int idx, int total, String visualNotes) {
        String part = total == 1 ? "" : "（这是会议的第 " + idx + "/" + total + " 段，只整理这一段的内容）";
        String visual = StringUtils.hasText(visualNotes) ? "\n\n屏幕 / PPT 关键帧内容（辅助参考）：\n" + visualNotes : "";
        return "会议标题：" + title + part + visual + "\n\n转写稿：\n" + c.text();
    }

    private String reducePrompt(String title, List<Chunk> chunks, List<MeetingMinutes> partials, String visualNotes) {
        StringBuilder sb = new StringBuilder("会议标题：").append(title).append("\n\n");
        if (StringUtils.hasText(visualNotes)) {
            sb.append("屏幕 / PPT 关键帧内容：\n").append(visualNotes).append("\n\n");
        }
        for (int i = 0; i < partials.size(); i++) {
            sb.append("## 第 ").append(i + 1).append(" 段（句子 #").append(chunks.get(i).fromSeq())
                    .append(" 到 #").append(chunks.get(i).toSeq()).append("）\n");
            try {
                sb.append(objectMapper.writeValueAsString(partials.get(i))).append("\n\n");
            } catch (JsonProcessingException e) {
                throw new IllegalStateException(e);
            }
        }
        return sb.toString();
    }

    /**
     * 清洗模型输出（防幻觉的最后一道关）：
     *   - refs 只保留 [min, max] 范围内的编号，去重排序；超出范围的说明是模型编造的，计数
     *   - 去掉没有标题的议题、没有内容的待办；null 列表换成空列表
     * 注意这里只能检查"编号存不存在"，检查不了"编号对应的句子是否真的支持这个结论"，
     * 后者需要再用模型做一次校验，成本更高（第 7 步评测时可以抽样人工检查）。
     */
    static MeetingMinutes sanitize(MeetingMinutes m, int min, int max, AtomicInteger invalid) {
        List<Topic> topics = nullToEmpty(m.topics()).stream()
                .filter(Objects::nonNull)
                .filter(t -> StringUtils.hasText(t.title()))
                .map(t -> new Topic(t.title().trim(), t.summary(), nullToEmpty(t.conclusions()),
                        validRefs(t.refs(), min, max, invalid)))
                .toList();
        List<Todo> todos = nullToEmpty(m.todos()).stream()
                .filter(Objects::nonNull)
                .filter(t -> StringUtils.hasText(t.task()))
                .map(t -> new Todo(t.task().trim(), blankToNull(t.owner()), blankToNull(t.due()),
                        validRefs(t.refs(), min, max, invalid)))
                .toList();
        return new MeetingMinutes(m.overview(), topics, todos);
    }

    private static List<Integer> validRefs(List<Integer> refs, int min, int max, AtomicInteger invalid) {
        LinkedHashSet<Integer> ok = new LinkedHashSet<>();
        for (Integer r : nullToEmpty(refs)) {
            if (r != null && r >= min && r <= max) {
                ok.add(r);
            } else {
                invalid.incrementAndGet();
            }
        }
        return ok.stream().sorted().toList();
    }

    private static <T> List<T> nullToEmpty(List<T> list) {
        return list == null ? List.of() : list;
    }

    private static String blankToNull(String s) {
        return StringUtils.hasText(s) && !"null".equalsIgnoreCase(s.trim()) ? s.trim() : null;
    }
}

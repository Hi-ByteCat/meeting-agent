package com.meetingagent.transcript;

import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ResponseEntity;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.ResponseFormat;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 用大模型校对语音识别结果（第 7 步）。
 *
 * 评测结论（AliMeeting 8 场会议，见 README 和 eval/asr_bench.py）：
 * - 让模型"纠错 + 润色"会把语气词、重复都删掉，改坏的句子是改对的 2 倍，字错率反而升高 3.4 个点；
 * - 只改同音错字 + 代码防护：术语识别率 71.0% → 74.5%，改对 78 句、改坏 20 句。
 * 所以这里的提示词、分块大小和防护规则都和评测时的"严格模式 + 防护"保持一致——上线的就是测过的配置。
 *
 * 流程：
 * 1. 先让模型通读转写稿，提取会议里的专有名词和术语，作为校对时的参考术语表（不需要用户提供）；
 * 2. 每 40 句一块，并行发给模型，模型只返回需要修改的句子；
 * 3. 每处修改过一遍防护：改动超过原句 30%（短句至少允许 2 个字）就当作改写，拒绝。
 */
@Slf4j
@Component
public class TranscriptCorrector {

    static final String TERMS_SYSTEM = """
            下面是一场多人会议的【语音识别结果】，里面可能有同音字、近音字错误。
            请先判断会议的主题和领域，再列出会议中出现的【专有名词和领域术语】（公司/品牌、产品名、特定地名/机构、人名、政策/专业术语等）的正确写法。
            要求：1. 只列确实在会议里出现过的词，不要联想会议里没说过的词；
            2. 如果识别结果里某个词明显是术语的同音误写，输出它的正确写法；
            3. 严格排除通用日常词（如“会议室”“工位”“写字楼”“部门负责人”“公司”“方案”“问题”等普通办公词汇）；
            4. 不要重复罗列同族/包含关系的词（例如已有“东三环”就不要再单列“三环”，已有“大会议室”就不要再单列“会议室”）；
            5. 每个 2 到 8 个字，宁缺毋滥，一般输出 3 到 15 个，最多 20 个。
            输出 JSON：{"topic": "一句话概括会议主题", "terms": ["...", "..."]}
            """;

    static final String CORRECT_SYSTEM = """
            你是会议转写的校对员。输入是一场多人会议远场录音的语音识别结果，每行一句，格式为：编号|说话人|文本。
            你的任务【只有两个】：
            A. 改正语音识别造成的错字——同音字、近音字、专有名词或术语写错；
            B. 去除明显的语音识别卡顿叠字（如“公公公公交”→“公交”、“三环环里”→“三环里”、“到到环环”→“到三环”）。
            必须遵守：
            1. 保留自然口语原貌：语气词（嗯、啊、呃、哦）、口头禅、儿化音、正常口语停顿，一律不改；
            2. 不增加、不删除实义内容，不改写句式，不调整语序；
            3. 数字保持汉字写法，不要改成阿拉伯数字；
            4. 没有把握就不改。宁可漏改，不要改错。
            以 JSON 格式只输出有修改的句子（给出改正后的整句）：{"corrections": [{"id": 编号, "text": "改正后的整句"}]}；都不需要改就输出 {"corrections": []}。
            """;

    /** 校对要求稳定、不发挥：温度 0 + JSON 模式（DeepSeek 的 JSON 模式要求提示词里出现 "json" 这个词） */
    private static final OpenAiChatOptions OPTIONS = OpenAiChatOptions.builder()
            .temperature(0.0)
            .responseFormat(ResponseFormat.builder().type(ResponseFormat.Type.JSON_OBJECT).build())
            .build();

    /** 术语提取最多看多少字：只是为了知道会议在聊什么领域，不需要全文 */
    private static final int TERMS_INPUT_CHARS = 30000;
    private static final int MAX_TERMS = 30;

    record TermsResult(String topic, List<String> terms) {
    }

    record CorrectionList(List<Item> corrections) {
        record Item(Integer id, String text) {
        }
    }

    /** 一处修改：seq 是句子编号，before/after 是修改前后的整句 */
    public record Correction(int seq, String before, String after) {
    }

    public record Result(List<Correction> accepted, int rejected, List<String> terms,
                         long promptTokens, long completionTokens, int failedChunks) {
    }

    private final ChatClient chatClient;
    private final int chunkSize;
    private final double maxEditRatio;
    private final Semaphore llmPermits;

    public TranscriptCorrector(ChatClient chatClient,
                               @Value("${app.correction.chunk-size}") int chunkSize,
                               @Value("${app.correction.max-edit-ratio}") double maxEditRatio,
                               @Value("${app.correction.max-parallel}") int maxParallel) {
        this.chatClient = chatClient;
        this.chunkSize = chunkSize;
        this.maxEditRatio = maxEditRatio;
        this.llmPermits = new Semaphore(maxParallel);
    }

    /**
     * @param userHotwords 用户上传时填的热词，会和模型提取的术语合并成参考术语表
     */
    public Result correct(List<TranscriptSegment> segments, String userHotwords) throws InterruptedException {
        AtomicLong prompt = new AtomicLong(), completion = new AtomicLong();
        List<String> terms = extractTerms(segments, prompt, completion);
        Set<String> glossary = new LinkedHashSet<>();
        if (StringUtils.hasText(userHotwords)) {
            glossary.addAll(List.of(userHotwords.trim().split("\\s+")));
        }
        glossary.addAll(terms);
        String note = glossary.isEmpty() ? "" : "参考术语表（会议中可能出现的词的正确写法）：" + String.join("、", glossary) + "\n\n";

        Map<Integer, TranscriptSegment> bySeq = segments.stream()
                .collect(Collectors.toMap(TranscriptSegment::getSeq, Function.identity()));
        List<List<TranscriptSegment>> chunks = new ArrayList<>();
        for (int i = 0; i < segments.size(); i += chunkSize) {
            chunks.add(segments.subList(i, Math.min(i + chunkSize, segments.size())));
        }

        // 每块一个虚拟线程并行请求（IO 等待为主），信号量限制同时请求大模型的数量，防止触发限流
        List<CorrectionList.Item> raw = new ArrayList<>();
        int failed = 0;
        try (ExecutorService vt = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<List<CorrectionList.Item>>> futures = new ArrayList<>();
            for (List<TranscriptSegment> chunk : chunks) {
                futures.add(vt.submit(() -> correctChunk(chunk, note, prompt, completion)));
            }
            for (Future<List<CorrectionList.Item>> f : futures) {
                try {
                    raw.addAll(f.get());
                } catch (ExecutionException e) {
                    // 某一块失败（超时、返回格式错误）就跳过这一块：校对是锦上添花，不能因为它让整场会议失败
                    failed++;
                    log.warn("一块转写校对失败，跳过：{}", e.getCause().toString());
                }
            }
        }

        Selection sel = select(raw, bySeq, maxEditRatio);
        List<Correction> merged = mergeWithStutterCleanup(sel.accepted(), segments);
        return new Result(merged, sel.rejected(), terms, prompt.get(), completion.get(), failed);
    }

    record Selection(List<Correction> accepted, int rejected) {
    }

    /**
     * 过滤模型返回的修改：编号不存在（模型编造）或重复的丢掉；只改了标点的不算修改；
     * 改动过大的被防护拒绝（计数，方便观察模型是否"不听话"）
     */
    static Selection select(List<CorrectionList.Item> raw, Map<Integer, TranscriptSegment> bySeq, double maxEditRatio) {
        List<Correction> accepted = new ArrayList<>();
        int rejected = 0;
        Set<Integer> seen = new HashSet<>();
        for (CorrectionList.Item item : raw) {
            TranscriptSegment seg = item.id() == null ? null : bySeq.get(item.id());
            if (seg == null || item.text() == null || !seen.add(item.id())) {
                continue;
            }
            if (normalize(seg.getText()).equals(normalize(item.text()))) {
                continue;
            }
            if (guard(seg.getText(), item.text(), maxEditRatio) != null) {
                rejected++;
                continue;
            }
            accepted.add(new Correction(seg.getSeq(), seg.getText(), item.text()));
        }
        return new Selection(accepted, rejected);
    }

    private List<String> extractTerms(List<TranscriptSegment> segments, AtomicLong prompt, AtomicLong completion)
            throws InterruptedException {
        StringBuilder sb = new StringBuilder();
        for (TranscriptSegment s : segments) {
            if (sb.length() > TERMS_INPUT_CHARS) {
                break;
            }
            sb.append(speakerLabel(s)).append(": ").append(s.getText()).append('\n');
        }
        try {
            TermsResult r = call(TERMS_SYSTEM, sb.toString(), TermsResult.class, prompt, completion);
            if (r == null || r.terms() == null) {
                return List.of();
            }
            return dedupTerms(r.terms(), MAX_TERMS);
        } catch (RuntimeException e) {
            // 提取不到术语也能继续校对，只是少了参考
            log.warn("术语提取失败，不带术语表继续校对：{}", e.toString());
            return List.of();
        }
    }

    private List<CorrectionList.Item> correctChunk(List<TranscriptSegment> chunk, String note,
                                                   AtomicLong prompt, AtomicLong completion) throws InterruptedException {
        String lines = chunk.stream()
                .map(s -> s.getSeq() + "|" + speakerLabel(s) + "|" + s.getText())
                .collect(Collectors.joining("\n"));
        CorrectionList r = call(CORRECT_SYSTEM, note + lines, CorrectionList.class, prompt, completion);
        return r == null || r.corrections() == null ? List.of() : r.corrections();
    }

    private <T> T call(String system, String user, Class<T> type, AtomicLong prompt, AtomicLong completion)
            throws InterruptedException {
        llmPermits.acquire();
        try {
            ResponseEntity<ChatResponse, T> r = chatClient.prompt()
                    .system(system)
                    .user(user)
                    .options(OPTIONS)
                    .call()
                    .responseEntity(type);
            if (r.response() != null && r.response().getMetadata().getUsage() != null) {
                var usage = r.response().getMetadata().getUsage();
                prompt.addAndGet(usage.getPromptTokens() == null ? 0 : usage.getPromptTokens());
                completion.addAndGet(usage.getCompletionTokens() == null ? 0 : usage.getCompletionTokens());
            }
            return r.entity();
        } finally {
            llmPermits.release();
        }
    }

    private static String speakerLabel(TranscriptSegment s) {
        return s.getSpeaker() == null ? "未知" : "说话人" + s.getSpeaker();
    }

    /**
     * 代码层防护：返回拒绝原因，null 表示通过。
     * 提示词只是"请求"，模型不一定照做，所以在代码里再卡一道——纠错应该是小修小补。
     */
    static String guard(String before, String after, double maxEditRatio) {
        String b = normalize(before), a = normalize(after);
        if (a.isEmpty()) {
            return "改成了空句";
        }
        if (editDistance(b, a) > Math.max(2, maxEditRatio * b.length())) {
            return "改动过大";
        }
        return null;
    }

    private static final String KEEP_LAUGH = "哈呵嘿嘻";
    private static final String KEEP_TRIPLE = "对是好行嗯啊哦呃哎呀哇" + KEEP_LAUGH;
    private static final String MODIFIER_PREFIX = "东西南北大小中新老高低前后上下左右";

    /**
     * 清理语音识别常见的机械卡顿叠字（如远场重叠说话时 Paraformer 产生的"公公公公交"→"公交"），
     * 同时保留正常口语里的笑声（"哈哈哈哈"）和三连应答（"对对对""好好好"）。
     */
    static String cleanStutter(String text) {
        if (!StringUtils.hasText(text)) {
            return text;
        }
        StringBuilder out = new StringBuilder(text.length());
        int i = 0;
        int n = text.length();
        while (i < n) {
            char c = text.charAt(i);
            int j = i + 1;
            while (j < n && text.charAt(j) == c) {
                j++;
            }
            int run = j - i;
            boolean isCjk = Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN;
            if (isCjk && run >= 3) {
                if (KEEP_LAUGH.indexOf(c) >= 0) {
                    out.append(text, i, j);
                } else if (run == 3 && KEEP_TRIPLE.indexOf(c) >= 0) {
                    out.append(text, i, j);
                } else {
                    out.append(c);
                }
            } else {
                out.append(text, i, j);
            }
            i = j;
        }
        return out.toString();
    }

    /** 把大模型纠错与规则层卡顿叠字清理合并：每条修改都以原始转写为 before，支持一键还原原文 */
    static List<Correction> mergeWithStutterCleanup(List<Correction> llmAccepted, List<TranscriptSegment> segments) {
        Map<Integer, Correction> bySeq = new java.util.LinkedHashMap<>();
        for (Correction c : llmAccepted) {
            String cleaned = cleanStutter(c.after());
            bySeq.put(c.seq(), new Correction(c.seq(), c.before(), cleaned));
        }
        for (TranscriptSegment s : segments) {
            if (bySeq.containsKey(s.getSeq())) {
                continue;
            }
            String cleaned = cleanStutter(s.getText());
            if (!Objects.equals(s.getText(), cleaned)) {
                bySeq.put(s.getSeq(), new Correction(s.getSeq(), s.getText(), cleaned));
            }
        }
        return List.copyOf(bySeq.values());
    }

    /** 关键词去重：去除大小写重复，以及被多个更具体复合词/方位大小修饰词包含的泛词（如 三环/东三环、会议室/大会议室/小会议室） */
    static List<String> dedupTerms(List<String> raw, int limit) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        Map<String, String> uniq = new java.util.LinkedHashMap<>();
        for (String t : raw) {
            if (!StringUtils.hasText(t)) {
                continue;
            }
            String trimmed = t.trim();
            if (trimmed.length() < 2 || trimmed.length() > 16) {
                continue;
            }
            uniq.putIfAbsent(trimmed.toLowerCase(), trimmed);
        }
        List<String> list = new ArrayList<>(uniq.values());
        List<String> filtered = new ArrayList<>();
        for (String a : list) {
            int containedCount = 0;
            boolean hasModifiedVariant = false;
            for (String b : list) {
                if (b.length() <= a.length() || !b.contains(a)) {
                    continue;
                }
                containedCount++;
                if (b.length() == a.length() + 1 && b.endsWith(a) && MODIFIER_PREFIX.indexOf(b.charAt(0)) >= 0) {
                    hasModifiedVariant = true;
                }
            }
            if (containedCount >= 2 || hasModifiedVariant) {
                continue;
            }
            filtered.add(a);
            if (filtered.size() >= limit) {
                break;
            }
        }
        return filtered;
    }

    /** 和评测一样，只比较文字、字母和数字，去掉标点和空格 */
    static String normalize(String text) {
        return text == null ? "" : text.replaceAll("[^\\p{L}\\p{N}]", "").toLowerCase();
    }

    /** 编辑距离（替换、插入、删除各算 1），两行滚动数组，按 Unicode 码点比较 */
    static int editDistance(String x, String y) {
        int[] a = x.codePoints().toArray(), b = y.codePoints().toArray();
        int[] prev = new int[b.length + 1], cur = new int[b.length + 1];
        for (int j = 0; j <= b.length; j++) {
            prev[j] = j;
        }
        for (int i = 1; i <= a.length; i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length; j++) {
                int sub = prev[j - 1] + (a[i - 1] == b[j - 1] ? 0 : 1);
                cur[j] = Math.min(sub, Math.min(prev[j], cur[j - 1]) + 1);
            }
            int[] t = prev;
            prev = cur;
            cur = t;
        }
        return prev[b.length];
    }
}

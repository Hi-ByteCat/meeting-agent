package com.meetingagent.speaker;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 声纹匹配与向量融合纯逻辑（无外部依赖，方便精确单测）。
 *
 * 采用贪心 1-to-1 分配：先把所有超过阈值的 (说话人, 声纹档案) 对按余弦相似度从高到低排序，
 * 依次配对，确保同一场会议里不会把两个不同说话人错配成同一个人。
 */
public final class SpeakerMatcher {

    public record ProfileCandidate(Long voiceprintId, String name, List<Float> embedding) {
    }

    public record Match(Long voiceprintId, String name, double score) {
    }

    private record Pair(int speakerIndex, ProfileCandidate profile, double score) {
    }

    private SpeakerMatcher() {
    }

    public static List<Float> normalize(List<Float> vec) {
        if (vec == null || vec.isEmpty()) {
            return List.of();
        }
        double sumSq = 0;
        for (Float f : vec) {
            if (f == null || !Float.isFinite(f)) {
                return List.of();
            }
            sumSq += (double) f * f;
        }
        double norm = Math.sqrt(sumSq);
        if (norm < 1e-8) {
            return List.of();
        }
        List<Float> out = new ArrayList<>(vec.size());
        for (Float f : vec) {
            out.add((float) (f / norm));
        }
        return out;
    }

    public static double cosineSimilarity(List<Float> a, List<Float> b) {
        if (a == null || b == null || a.isEmpty() || a.size() != b.size()) {
            return 0.0;
        }
        double dot = 0, na = 0, nb = 0;
        for (int i = 0; i < a.size(); i++) {
            double x = a.get(i);
            double y = b.get(i);
            dot += x * y;
            na += x * x;
            nb += y * y;
        }
        double denom = Math.sqrt(na) * Math.sqrt(nb);
        return denom < 1e-8 ? 0.0 : dot / denom;
    }

    /**
     * 把本场会议的说话人向量与声纹库做一对一匹配，只保留余弦相似度 >= threshold 的结果。
     */
    public static Map<Integer, Match> match(Map<Integer, List<Float>> speakerEmbeddings,
                                            List<ProfileCandidate> profiles,
                                            double threshold) {
        if (speakerEmbeddings == null || speakerEmbeddings.isEmpty() || profiles == null || profiles.isEmpty()) {
            return Map.of();
        }
        List<Pair> pairs = new ArrayList<>();
        for (Map.Entry<Integer, List<Float>> e : speakerEmbeddings.entrySet()) {
            if (e.getKey() == null || e.getValue() == null || e.getValue().isEmpty()) {
                continue;
            }
            for (ProfileCandidate p : profiles) {
                if (p.embedding() == null || p.embedding().isEmpty()) {
                    continue;
                }
                double score = cosineSimilarity(e.getValue(), p.embedding());
                if (score >= threshold) {
                    pairs.add(new Pair(e.getKey(), p, score));
                }
            }
        }
        pairs.sort(Comparator.comparingDouble(Pair::score).reversed());

        Map<Integer, Match> result = new HashMap<>();
        Set<Long> usedProfiles = new HashSet<>();
        for (Pair p : pairs) {
            if (result.containsKey(p.speakerIndex()) || usedProfiles.contains(p.profile().voiceprintId())) {
                continue;
            }
            result.put(p.speakerIndex(), new Match(p.profile().voiceprintId(), p.profile().name(), p.score()));
            usedProfiles.add(p.profile().voiceprintId());
        }
        return result;
    }

    /**
     * 增量融合新声纹样本：按历史样本数加权平均后重新 L2 归一化，让档案随会议积累越来越稳。
     */
    public static List<Float> blend(List<Float> existing, int existingCount, List<Float> incoming) {
        List<Float> normIncoming = normalize(incoming);
        if (normIncoming.isEmpty()) {
            return existing == null ? List.of() : normalize(existing);
        }
        List<Float> normExisting = normalize(existing);
        if (normExisting.isEmpty() || existingCount <= 0 || normExisting.size() != normIncoming.size()) {
            return normIncoming;
        }
        int weight = Math.min(existingCount, 20); // 上限 20，防止过老的声纹完全盖过新样本
        List<Float> merged = new ArrayList<>(normIncoming.size());
        for (int i = 0; i < normIncoming.size(); i++) {
            merged.add((normExisting.get(i) * weight + normIncoming.get(i)) / (weight + 1));
        }
        return normalize(merged);
    }
}

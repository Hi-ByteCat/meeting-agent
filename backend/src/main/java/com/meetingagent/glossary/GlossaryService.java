package com.meetingagent.glossary;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.meetingagent.common.BizException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 团队术语库管理：沉淀人名、项目名、专有名词，并在转写与大模型校对时自动合并进热词/参考表。
 */
@Service
@RequiredArgsConstructor
public class GlossaryService {

    private final GlossaryTermMapper mapper;

    public record TermVO(Long id, String term, String category, String aliases,
                         LocalDateTime createdAt, LocalDateTime updatedAt) {
        static TermVO from(GlossaryTerm t) {
            return new TermVO(t.getId(), t.getTerm(), t.getCategory(), t.getAliases(),
                    t.getCreatedAt(), t.getUpdatedAt());
        }
    }

    public List<TermVO> list(String keyword) {
        return mapper.selectList(new LambdaQueryWrapper<GlossaryTerm>()
                        .and(StringUtils.hasText(keyword), w -> w
                                .like(GlossaryTerm::getTerm, keyword.trim())
                                .or().like(GlossaryTerm::getAliases, keyword.trim())
                                .or().like(GlossaryTerm::getCategory, keyword.trim()))
                        .orderByDesc(GlossaryTerm::getUpdatedAt)
                        .orderByDesc(GlossaryTerm::getId))
                .stream().map(TermVO::from).toList();
    }

    public TermVO upsert(String rawTerm, String category, String aliases) {
        if (!StringUtils.hasText(rawTerm) || rawTerm.trim().length() > 64) {
            throw BizException.badRequest("术语不能为空且不超过 64 字");
        }
        String term = rawTerm.trim();
        GlossaryTerm existing = mapper.selectOne(new LambdaQueryWrapper<GlossaryTerm>()
                .eq(GlossaryTerm::getTerm, term));
        if (existing == null) {
            GlossaryTerm t = new GlossaryTerm();
            t.setTerm(term);
            t.setCategory(clean(category, 32));
            t.setAliases(clean(aliases, 255));
            mapper.insert(t);
            return TermVO.from(mapper.selectById(t.getId()));
        }
        if (category != null) {
            existing.setCategory(clean(category, 32));
        }
        if (aliases != null) {
            existing.setAliases(clean(aliases, 255));
        }
        mapper.updateById(existing);
        return TermVO.from(mapper.selectById(existing.getId()));
    }

    public TermVO update(Long id, String rawTerm, String category, String aliases) {
        GlossaryTerm existing = mapper.selectById(id);
        if (existing == null) {
            throw BizException.notFound("术语不存在：" + id);
        }
        if (!StringUtils.hasText(rawTerm) || rawTerm.trim().length() > 64) {
            throw BizException.badRequest("术语不能为空且不超过 64 字");
        }
        String term = rawTerm.trim();
        if (!term.equals(existing.getTerm())) {
            boolean dup = mapper.exists(new LambdaQueryWrapper<GlossaryTerm>()
                    .eq(GlossaryTerm::getTerm, term)
                    .ne(GlossaryTerm::getId, id));
            if (dup) {
                throw BizException.badRequest("术语「" + term + "」已存在");
            }
            existing.setTerm(term);
        }
        existing.setCategory(clean(category, 32));
        existing.setAliases(clean(aliases, 255));
        mapper.updateById(existing);
        return TermVO.from(mapper.selectById(id));
    }

    public int batchAdd(List<String> terms, String category) {
        if (terms == null || terms.isEmpty()) {
            return 0;
        }
        int added = 0;
        for (String raw : terms) {
            if (!StringUtils.hasText(raw)) {
                continue;
            }
            String term = raw.trim();
            if (term.length() > 64) {
                continue;
            }
            boolean exists = mapper.exists(new LambdaQueryWrapper<GlossaryTerm>().eq(GlossaryTerm::getTerm, term));
            if (!exists) {
                GlossaryTerm t = new GlossaryTerm();
                t.setTerm(term);
                t.setCategory(clean(category, 32));
                mapper.insert(t);
                added++;
            }
        }
        return added;
    }

    public void delete(Long id) {
        if (mapper.deleteById(id) == 0) {
            throw BizException.notFound("术语不存在：" + id);
        }
    }

    /** 把单场会议热词与团队术语库合并去重（单场热词优先，避免超长被截断） */
    public String mergeHotwords(String meetingHotwords) {
        List<String> global = mapper.selectList(new LambdaQueryWrapper<GlossaryTerm>()
                        .orderByDesc(GlossaryTerm::getUpdatedAt).last("LIMIT 200"))
                .stream().map(GlossaryTerm::getTerm).toList();
        return mergeHotwords(meetingHotwords, global, 500);
    }

    /** 供大模型校对使用的参考词表（带上 aliases 提示常见误写） */
    public String buildCorrectionHint(String meetingHotwords) {
        List<GlossaryTerm> global = mapper.selectList(new LambdaQueryWrapper<GlossaryTerm>()
                .orderByDesc(GlossaryTerm::getUpdatedAt).last("LIMIT 200"));
        Set<String> items = new LinkedHashSet<>();
        if (StringUtils.hasText(meetingHotwords)) {
            for (String w : meetingHotwords.trim().split("\\s+")) {
                if (StringUtils.hasText(w)) {
                    items.add(w);
                }
            }
        }
        for (GlossaryTerm t : global) {
            if (StringUtils.hasText(t.getAliases())) {
                items.add(t.getTerm() + "(常见误写:" + t.getAliases().trim() + ")");
            } else {
                items.add(t.getTerm());
            }
        }
        return String.join(" ", items);
    }

    static String mergeHotwords(String meetingHotwords, List<String> globalTerms, int maxChars) {
        Set<String> merged = new LinkedHashSet<>();
        if (StringUtils.hasText(meetingHotwords)) {
            for (String w : meetingHotwords.trim().split("\\s+")) {
                if (StringUtils.hasText(w)) {
                    merged.add(w);
                }
            }
        }
        if (globalTerms != null) {
            for (String t : globalTerms) {
                if (StringUtils.hasText(t)) {
                    merged.add(t.trim());
                }
            }
        }
        StringBuilder sb = new StringBuilder();
        for (String w : merged) {
            int nextLen = sb.isEmpty() ? w.length() : sb.length() + 1 + w.length();
            if (nextLen > maxChars) {
                break;
            }
            if (!sb.isEmpty()) {
                sb.append(' ');
            }
            sb.append(w);
        }
        return sb.isEmpty() ? null : sb.toString();
    }

    private static String clean(String s, int max) {
        if (!StringUtils.hasText(s)) {
            return null;
        }
        s = s.trim();
        return s.length() <= max ? s : s.substring(0, max);
    }
}

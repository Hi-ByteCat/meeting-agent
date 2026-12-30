package com.meetingagent.summary;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.meetingagent.common.BizException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class SummaryTemplateService {

    private final SummaryTemplateMapper mapper;

    public record TemplateVO(Long id, String code, String name, String description, String instruction, boolean builtin) {
        static TemplateVO from(SummaryTemplate t) {
            return new TemplateVO(t.getId(), t.getCode(), t.getName(), t.getDescription(),
                    t.getInstruction(), Boolean.TRUE.equals(t.getBuiltin()));
        }
    }

    public List<TemplateVO> list() {
        return mapper.selectList(new LambdaQueryWrapper<SummaryTemplate>()
                        .orderByDesc(SummaryTemplate::getBuiltin)
                        .orderByAsc(SummaryTemplate::getId))
                .stream().map(TemplateVO::from).toList();
    }

    public SummaryTemplate findByCode(String code) {
        if (!StringUtils.hasText(code)) {
            return null;
        }
        return mapper.selectOne(new LambdaQueryWrapper<SummaryTemplate>()
                .eq(SummaryTemplate::getCode, code.trim()));
    }

    public TemplateVO create(String name, String description, String instruction) {
        if (!StringUtils.hasText(name) || name.trim().length() > 64) {
            throw BizException.badRequest("模板名称不能为空且不超过 64 字");
        }
        if (!StringUtils.hasText(instruction) || instruction.trim().length() > 2000) {
            throw BizException.badRequest("模板指令不能为空且不超过 2000 字");
        }
        SummaryTemplate t = new SummaryTemplate();
        t.setCode("custom_" + UUID.randomUUID().toString().substring(0, 8));
        t.setName(name.trim());
        t.setDescription(StringUtils.hasText(description) ? description.trim() : null);
        t.setInstruction(instruction.trim());
        t.setBuiltin(false);
        mapper.insert(t);
        return TemplateVO.from(mapper.selectById(t.getId()));
    }

    public void delete(Long id) {
        SummaryTemplate t = mapper.selectById(id);
        if (t == null) {
            throw BizException.notFound("模板不存在：" + id);
        }
        if (Boolean.TRUE.equals(t.getBuiltin())) {
            throw BizException.badRequest("内置模板不能删除");
        }
        mapper.deleteById(id);
    }
}

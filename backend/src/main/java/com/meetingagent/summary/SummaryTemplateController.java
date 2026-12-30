package com.meetingagent.summary;

import com.meetingagent.common.Result;
import com.meetingagent.summary.SummaryTemplateService.TemplateVO;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/summary-templates")
@RequiredArgsConstructor
public class SummaryTemplateController {

    private final SummaryTemplateService templateService;

    public record CreateTemplateRequest(String name, String description, String instruction) {
    }

    @GetMapping
    public Result<List<TemplateVO>> list() {
        return Result.ok(templateService.list());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Result<TemplateVO> create(@RequestBody CreateTemplateRequest req) {
        return Result.ok(templateService.create(req.name(), req.description(), req.instruction()));
    }

    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        templateService.delete(id);
        return Result.ok(null);
    }
}

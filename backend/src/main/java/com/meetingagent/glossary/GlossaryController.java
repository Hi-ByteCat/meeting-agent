package com.meetingagent.glossary;

import com.meetingagent.common.Result;
import com.meetingagent.glossary.GlossaryService.TermVO;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/glossary")
@RequiredArgsConstructor
public class GlossaryController {

    private final GlossaryService glossaryService;

    public record UpsertRequest(String term, String category, String aliases) {
    }

    public record BatchRequest(List<String> terms, String category) {
    }

    @GetMapping
    public Result<List<TermVO>> list(@RequestParam(required = false) String keyword) {
        return Result.ok(glossaryService.list(keyword));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Result<TermVO> upsert(@RequestBody UpsertRequest req) {
        return Result.ok(glossaryService.upsert(req.term(), req.category(), req.aliases()));
    }

    @PutMapping("/{id}")
    public Result<TermVO> update(@PathVariable Long id, @RequestBody UpsertRequest req) {
        return Result.ok(glossaryService.update(id, req.term(), req.category(), req.aliases()));
    }

    @PostMapping("/batch")
    public Result<Map<String, Integer>> batch(@RequestBody BatchRequest req) {
        return Result.ok(Map.of("added", glossaryService.batchAdd(req.terms(), req.category())));
    }

    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        glossaryService.delete(id);
        return Result.ok(null);
    }
}

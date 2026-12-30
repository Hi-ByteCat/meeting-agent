package com.meetingagent.todo;

import com.meetingagent.common.Result;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 待办接口
 *   GET    /api/todos?owner=&status=&meetingId=
 *   POST   /api/todos                  新建
 *   PATCH  /api/todos/{id}             改状态
 *   DELETE /api/todos/{id}             删除（Agent 没有删除工具，只能在这里删）
 */
@RestController
@RequestMapping("/api/todos")
@RequiredArgsConstructor
public class TodoController {

    private final TodoService todoService;

    public record CreateRequest(@NotBlank @Size(max = 500) String task, @Size(max = 100) String owner,
                                @Size(max = 100) String due, Long meetingId) {
    }

    public record UpdateRequest(String status, @Size(max = 500) String task,
                                @Size(max = 100) String owner, @Size(max = 100) String due) {
    }

    @GetMapping
    public Result<List<TodoService.TodoVO>> list(@RequestParam(required = false) String owner,
                                                 @RequestParam(required = false) String status,
                                                 @RequestParam(required = false) Long meetingId) {
        return Result.ok(todoService.list(owner, status, meetingId));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Result<TodoService.TodoVO> create(@Valid @RequestBody CreateRequest req) {
        return Result.ok(todoService.create(req.task(), req.owner(), req.due(), req.meetingId()));
    }

    @PatchMapping("/{id}")
    public Result<TodoService.TodoVO> update(@PathVariable Long id, @Valid @RequestBody UpdateRequest req) {
        return Result.ok(todoService.update(id, req.status(), req.task(), req.owner(), req.due()));
    }

    @DeleteMapping("/{id}")
    public Result<Void> delete(@PathVariable Long id) {
        todoService.delete(id);
        return Result.ok(null);
    }
}

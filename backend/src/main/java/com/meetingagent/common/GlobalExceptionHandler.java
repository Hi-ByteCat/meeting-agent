package com.meetingagent.common;

import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.io.IOException;

/**
 * 全局异常处理：Controller 里抛出的异常都在这里统一转成 Result，
 * 避免把 Java 异常堆栈直接返回给前端。
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    /** 参数校验失败，比如 message 为空 */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Result<Void> handleValidation(MethodArgumentNotValidException e) {
        String msg = e.getBindingResult().getFieldErrors().stream()
                .map(f -> f.getField() + ": " + f.getDefaultMessage())
                .findFirst().orElse("参数错误");
        return Result.fail(400, msg);
    }

    /** 业务异常：按异常里带的状态码返回，不打印堆栈 */
    @ExceptionHandler(BizException.class)
    public ResponseEntity<Result<Void>> handleBiz(BizException e) {
        return ResponseEntity.status(e.getStatus())
                .body(Result.fail(e.getStatus().value(), e.getMessage()));
    }

    /** 上传文件超过大小限制 */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    @ResponseStatus(HttpStatus.PAYLOAD_TOO_LARGE)
    public Result<Void> handleTooLarge(MaxUploadSizeExceededException e) {
        return Result.fail(413, "文件太大，超过上传限制");
    }

    /** 方法参数校验失败（如 size=1000 超过 @Max(100)），或参数类型不对（如 id=abc） */
    @ExceptionHandler({HandlerMethodValidationException.class, MethodArgumentTypeMismatchException.class})
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Result<Void> handleParam(Exception e) {
        return Result.fail(400, "参数不合法");
    }

    /** 缺少必填参数，比如上传时没带 file */
    @ExceptionHandler({MissingServletRequestPartException.class, MissingServletRequestParameterException.class})
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Result<Void> handleMissing(Exception e) {
        return Result.fail(400, "缺少参数：" + e.getMessage());
    }

    /** 地址不存在（接口写错、静态文件不存在）：返回 404，不当成服务错误打印堆栈 */
    @ExceptionHandler(NoResourceFoundException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public Result<Void> handleNotFound(NoResourceFoundException e) {
        return Result.fail(404, "地址不存在");
    }

    /** 请求方法不对，比如用 GET 调只支持 POST 的接口 */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    @ResponseStatus(HttpStatus.METHOD_NOT_ALLOWED)
    public Result<Void> handleMethod(HttpRequestMethodNotSupportedException e) {
        return Result.fail(405, "不支持 " + e.getMethod() + " 请求");
    }

    /** 兜底：其他未知异常（比如大模型接口超时、Key 错误） */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Result<Void>> handleOther(Exception e, HttpServletResponse response) {
        // 响应已经开始发送（典型场景：SSE 流式输出到一半），这时没法再改成 JSON 错误返回，
        // 只能记日志。其中最常见的是用户中途关掉网页导致连接断开，属于正常现象，不算服务错误。
        if (response.isCommitted()) {
            if (e instanceof IOException || e instanceof AsyncRequestNotUsableException) {
                log.debug("客户端已断开连接：{}", e.getMessage());
            } else {
                log.warn("响应已发送部分内容后出错：{}", e.toString());
            }
            return null;
        }
        // 详细原因只写日志，不返回给前端：异常信息里可能有内部服务地址、SQL 等，不应暴露
        log.error("请求处理失败", e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Result.fail(500, "服务异常，请稍后重试"));
    }
}

package com.meetingagent.common;

import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * 业务异常：可以预料到的错误（参数不对、记录不存在等），由全局异常处理转成对应的 HTTP 状态码和提示。
 * 和系统异常（数据库挂了、空指针）区分开：业务异常是给用户看的，系统异常要记 ERROR 日志排查。
 */
@Getter
public class BizException extends RuntimeException {

    private final HttpStatus status;

    public BizException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public static BizException badRequest(String message) {
        return new BizException(HttpStatus.BAD_REQUEST, message);
    }

    public static BizException notFound(String message) {
        return new BizException(HttpStatus.NOT_FOUND, message);
    }

    /** 当前状态不允许这个操作，比如正在转写时又点了"重新转写" */
    public static BizException conflict(String message) {
        return new BizException(HttpStatus.CONFLICT, message);
    }
}

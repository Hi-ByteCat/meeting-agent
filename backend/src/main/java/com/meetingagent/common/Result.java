package com.meetingagent.common;

/**
 * 统一返回格式：{"code":0,"message":"ok","data":...}
 * 前端只看 code 就知道成功与否，所有接口格式一致。面试常问"为什么要统一返回体"。
 */
public record Result<T>(int code, String message, T data) {

    public static <T> Result<T> ok(T data) {
        return new Result<>(0, "ok", data);
    }

    public static <T> Result<T> fail(int code, String message) {
        return new Result<>(code, message, null);
    }
}

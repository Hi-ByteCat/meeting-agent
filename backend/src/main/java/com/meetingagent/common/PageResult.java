package com.meetingagent.common;

import com.baomidou.mybatisplus.core.metadata.IPage;

import java.util.List;
import java.util.function.Function;

/**
 * 分页结果。不直接返回 MyBatis-Plus 的 IPage，是为了不把持久层的类型暴露给前端。
 */
public record PageResult<T>(long total, long page, long size, List<T> records) {

    public static <E, T> PageResult<T> of(IPage<E> page, Function<E, T> converter) {
        return new PageResult<>(page.getTotal(), page.getCurrent(), page.getSize(),
                page.getRecords().stream().map(converter).toList());
    }
}

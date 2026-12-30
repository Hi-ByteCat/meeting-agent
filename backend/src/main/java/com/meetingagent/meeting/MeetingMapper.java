package com.meetingagent.meeting;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/**
 * 继承 BaseMapper 就自动拥有 insert / selectById / selectPage / updateById / deleteById 等方法，
 * 不用写 SQL。复杂查询以后再加方法 + XML。
 */
@Mapper
public interface MeetingMapper extends BaseMapper<Meeting> {
}

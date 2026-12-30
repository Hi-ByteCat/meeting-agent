package com.meetingagent.summary;

import com.fasterxml.jackson.annotation.JsonPropertyDescription;

import java.util.List;

/**
 * 大模型输出的纪要结构。
 *
 * Spring AI 的 .entity(MeetingMinutes.class) 会根据这个类自动生成 JSON Schema 放进提示词，
 * 让模型按这个格式输出，再把返回的 JSON 反序列化成对象。
 * @JsonPropertyDescription 里的说明会写进 Schema，相当于给模型看的"字段注释"，对输出质量影响很大。
 */
public record MeetingMinutes(
        @JsonPropertyDescription("会议整体概述，100 到 200 字：开会目的、主要讨论内容、最终结果")
        String overview,
        @JsonPropertyDescription("按讨论顺序排列的议题")
        List<Topic> topics,
        @JsonPropertyDescription("会上明确分配或承诺要做的事；只是讨论中的观点不算待办")
        List<Todo> todos) {

    public record Topic(
            @JsonPropertyDescription("议题名称，15 字以内")
            String title,
            @JsonPropertyDescription("讨论要点，50 到 150 字，包含各方的主要观点")
            String summary,
            @JsonPropertyDescription("就这个议题达成的结论或决定；没有达成结论则为空列表")
            List<String> conclusions,
            @JsonPropertyDescription("依据的句子编号（转写稿中 # 后面的数字），给出 1 到 3 个最关键的")
            List<Integer> refs) {
    }

    public record Todo(
            @JsonPropertyDescription("要做的事，动宾结构，如\"整理竞品价格表\"")
            String task,
            @JsonPropertyDescription("负责人：对话中明确提到名字或角色就用它，否则用说话人标签如\"说话人1\"；没有明确负责人填 null")
            String owner,
            @JsonPropertyDescription("截止时间，照会上原话填写，如\"下周五\"；没提到填 null")
            String due,
            @JsonPropertyDescription("依据的句子编号，1 到 3 个")
            List<Integer> refs) {
    }
}

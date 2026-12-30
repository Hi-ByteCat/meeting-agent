package com.meetingagent.glossary;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class GlossaryServiceTest {

    @Test
    void mergeHotwordsDeduplicatesAndPrioritizesMeetingHotwords() {
        String merged = GlossaryService.mergeHotwords("张三 星火项目", List.of("星火项目", "李四", "飞书"), 500);
        assertThat(merged).isEqualTo("张三 星火项目 李四 飞书");
    }

    @Test
    void mergeHotwordsCapsAtMaxChars() {
        String merged = GlossaryService.mergeHotwords("张三", List.of("很长的项目名称一", "很长的项目名称二"), 12);
        assertThat(merged).isEqualTo("张三 很长的项目名称一");
    }

    @Test
    void mergeHotwordsReturnsNullWhenEmpty() {
        assertThat(GlossaryService.mergeHotwords("  ", List.of(), 100)).isNull();
    }
}

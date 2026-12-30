package com.meetingagent.meeting;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MeetingMetadataTest {

    @Test
    void parseAndJoinTagsDeduplicatesAndHandlesChineseComma() {
        List<String> parsed = MeetingVO.parseTags("周会，技术评审, 周会  产品");
        assertThat(parsed).containsExactly("周会", "技术评审", "产品");
        assertThat(MeetingVO.joinTags(parsed)).isEqualTo("周会,技术评审,产品");
        assertThat(MeetingVO.joinTags(List.of(" ", ""))).isNull();
    }
}

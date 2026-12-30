package com.meetingagent;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 启动类。@SpringBootApplication 会自动扫描本包及子包下的组件（Controller、Service、Config 等）。
 */
@SpringBootApplication
@EnableScheduling
public class MeetingAgentApplication {

    public static void main(String[] args) {
        SpringApplication.run(MeetingAgentApplication.class, args);
    }
}

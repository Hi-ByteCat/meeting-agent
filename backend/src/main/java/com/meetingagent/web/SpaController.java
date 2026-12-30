package com.meetingagent.web;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * 前端页面（Vue 打包后放在 classpath:static，由 Spring Boot 直接提供，和接口同一个端口，不需要跨域配置）。
 *
 * 前端用 history 路由，地址是 /meetings/3 而不是 /#/meetings/3。用户在这种地址上刷新时，
 * 浏览器会直接向后端请求 /meetings/3，这里把它转给 index.html，由前端路由渲染对应页面。
 * 接口都在 /api 下，不会冲突。
 */
@Controller
public class SpaController {

    @GetMapping({"/meetings", "/meetings/{id}", "/ask", "/agent", "/todos", "/voiceprints", "/glossary", "/dashboard"})
    public String index() {
        return "forward:/index.html";
    }
}

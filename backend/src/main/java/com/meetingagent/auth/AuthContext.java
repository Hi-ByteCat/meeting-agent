package com.meetingagent.auth;

/** 请求线程上下文中的当前登录用户（由 AuthFilter 写入并在请求结束时清理） */
public final class AuthContext {

    public record Principal(Long userId, String username, String displayName, String role) {
        public boolean isAdmin() {
            return "ADMIN".equalsIgnoreCase(role);
        }
    }

    private static final ThreadLocal<Principal> CURRENT = new ThreadLocal<>();

    private AuthContext() {
    }

    public static void set(Principal principal) {
        CURRENT.set(principal);
    }

    public static Principal get() {
        return CURRENT.get();
    }

    public static Long currentUserId() {
        Principal p = CURRENT.get();
        return p == null ? null : p.userId();
    }

    public static void clear() {
        CURRENT.remove();
    }
}

package com.meetingagent.auth;

import com.meetingagent.auth.AuthService.LoginResult;
import com.meetingagent.auth.AuthService.UserVO;
import com.meetingagent.common.Result;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;

    public record LoginRequest(String username, String password) {
    }

    public record RegisterRequest(String username, String password, String displayName) {
    }

    public record AuthStatus(boolean enabled, UserVO user) {
    }

    @GetMapping("/status")
    public Result<AuthStatus> status() {
        AuthContext.Principal p = AuthContext.get();
        UserVO user = p == null ? null : new UserVO(p.userId(), p.username(), p.displayName(), p.role());
        return Result.ok(new AuthStatus(authService.isEnabled(), user));
    }

    @PostMapping("/login")
    public Result<LoginResult> login(@RequestBody LoginRequest req) {
        return Result.ok(authService.login(req.username(), req.password()));
    }

    @PostMapping("/register")
    public Result<LoginResult> register(@RequestBody RegisterRequest req) {
        return Result.ok(authService.register(req.username(), req.password(), req.displayName()));
    }
}

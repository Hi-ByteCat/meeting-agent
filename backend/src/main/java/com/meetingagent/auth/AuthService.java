package com.meetingagent.auth;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.meetingagent.common.BizException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;

/**
 * 轻量认证服务：
 *   - PBKDF2-HMAC-SHA256 加盐密码哈希（无第三方重量级依赖）
 *   - HMAC-SHA256 签名无状态 Token（类 JWT），7 天有效
 *   - 默认关闭（AUTH_ENABLED=false），保持本机单人模式开箱即用；开启后自动初始化管理员账号
 */
@Slf4j
@Service
public class AuthService {

    private static final int PBKDF2_ITERS = 65_536;
    private static final int KEY_BITS = 256;
    private static final SecureRandom RNG = new SecureRandom();
    private static final Base64.Encoder B64_ENC = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64_DEC = Base64.getUrlDecoder();

    private final AppUserMapper userMapper;
    private final ObjectMapper objectMapper;
    private final boolean enabled;
    private final String secret;
    private final String adminUsername;
    private final String adminPassword;
    private final Duration tokenTtl;

    public AuthService(AppUserMapper userMapper,
                       ObjectMapper objectMapper,
                       @Value("${app.auth.enabled:false}") boolean enabled,
                       @Value("${app.auth.secret:meeting-agent-change-me-in-prod}") String secret,
                       @Value("${app.auth.admin-username:admin}") String adminUsername,
                       @Value("${app.auth.admin-password:admin123456}") String adminPassword,
                       @Value("${app.auth.token-ttl:P7D}") Duration tokenTtl) {
        this.userMapper = userMapper;
        this.objectMapper = objectMapper;
        this.enabled = enabled;
        this.secret = secret;
        this.adminUsername = adminUsername;
        this.adminPassword = adminPassword;
        this.tokenTtl = tokenTtl;
    }

    public record UserVO(Long id, String username, String displayName, String role) {
        static UserVO from(AppUser u) {
            return new UserVO(u.getId(), u.getUsername(), u.getDisplayName(), u.getRole());
        }
    }

    public record LoginResult(String token, UserVO user) {
    }

    public boolean isEnabled() {
        return enabled;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void seedAdminIfEnabled() {
        if (!enabled) {
            return;
        }
        try {
            if (userMapper.selectCount(null) == 0) {
                AppUser admin = new AppUser();
                admin.setUsername(adminUsername);
                admin.setDisplayName("管理员");
                admin.setRole("ADMIN");
                admin.setPasswordHash(hashPassword(adminPassword));
                userMapper.insert(admin);
                log.info("已初始化默认管理员账号：username={}", adminUsername);
            }
        } catch (Exception e) {
            log.warn("初始化默认管理员失败：{}", e.getMessage());
        }
    }

    public LoginResult register(String username, String password, String displayName) {
        if (!StringUtils.hasText(username) || !username.trim().matches("^[A-Za-z0-9_.-]{3,32}$")) {
            throw BizException.badRequest("用户名需为 3~32 位字母、数字、下划线或点");
        }
        if (password == null || password.length() < 6 || password.length() > 128) {
            throw BizException.badRequest("密码长度需为 6~128 位");
        }
        String uname = username.trim();
        if (userMapper.exists(new LambdaQueryWrapper<AppUser>().eq(AppUser::getUsername, uname))) {
            throw BizException.conflict("用户名已存在：" + uname);
        }
        AppUser u = new AppUser();
        u.setUsername(uname);
        u.setDisplayName(StringUtils.hasText(displayName) ? displayName.trim() : uname);
        u.setPasswordHash(hashPassword(password));
        u.setRole(userMapper.selectCount(null) == 0 ? "ADMIN" : "USER");
        userMapper.insert(u);
        return new LoginResult(issueToken(u), UserVO.from(u));
    }

    public LoginResult login(String username, String password) {
        if (!StringUtils.hasText(username) || !StringUtils.hasText(password)) {
            throw BizException.badRequest("请输入用户名和密码");
        }
        AppUser u = userMapper.selectOne(new LambdaQueryWrapper<AppUser>()
                .eq(AppUser::getUsername, username.trim()));
        if (u == null || !verifyPassword(password, u.getPasswordHash())) {
            throw new BizException(org.springframework.http.HttpStatus.UNAUTHORIZED, "用户名或密码错误");
        }
        return new LoginResult(issueToken(u), UserVO.from(u));
    }

    public String issueToken(AppUser user) {
        return issueToken(user.getId(), user.getUsername(), user.getDisplayName(), user.getRole(),
                System.currentTimeMillis() + tokenTtl.toMillis());
    }

    String issueToken(Long userId, String username, String displayName, String role, long expMs) {
        try {
            String payload = objectMapper.writeValueAsString(Map.of(
                    "uid", userId,
                    "u", username,
                    "n", displayName == null ? username : displayName,
                    "r", role == null ? "USER" : role,
                    "exp", expMs
            ));
            String encoded = B64_ENC.encodeToString(payload.getBytes(StandardCharsets.UTF_8));
            String sig = B64_ENC.encodeToString(hmacSha256(encoded));
            return encoded + "." + sig;
        } catch (Exception e) {
            throw new IllegalStateException("签发 Token 失败", e);
        }
    }

    public AuthContext.Principal verifyToken(String token) {
        if (!StringUtils.hasText(token)) {
            return null;
        }
        String[] parts = token.trim().split("\\.");
        if (parts.length != 2) {
            return null;
        }
        try {
            byte[] expectedSig = hmacSha256(parts[0]);
            byte[] actualSig = B64_DEC.decode(parts[1]);
            if (!MessageDigest.isEqual(expectedSig, actualSig)) {
                return null;
            }
            var node = objectMapper.readTree(B64_DEC.decode(parts[0]));
            long exp = node.path("exp").asLong(0);
            if (exp < System.currentTimeMillis()) {
                return null;
            }
            return new AuthContext.Principal(
                    node.path("uid").asLong(),
                    node.path("u").asText(),
                    node.path("n").asText(),
                    node.path("r").asText("USER")
            );
        } catch (Exception e) {
            return null;
        }
    }

    static String hashPassword(String password) {
        byte[] salt = new byte[16];
        RNG.nextBytes(salt);
        byte[] hash = pbkdf2(password, salt);
        return Base64.getEncoder().encodeToString(salt) + ":" + Base64.getEncoder().encodeToString(hash);
    }

    static boolean verifyPassword(String password, String stored) {
        if (password == null || stored == null || !stored.contains(":")) {
            return false;
        }
        String[] parts = stored.split(":", 2);
        try {
            byte[] salt = Base64.getDecoder().decode(parts[0]);
            byte[] expected = Base64.getDecoder().decode(parts[1]);
            byte[] actual = pbkdf2(password, salt);
            return MessageDigest.isEqual(expected, actual);
        } catch (Exception e) {
            return false;
        }
    }

    private static byte[] pbkdf2(String password, byte[] salt) {
        try {
            PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, PBKDF2_ITERS, KEY_BITS);
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (Exception e) {
            throw new IllegalStateException("密码哈希计算失败", e);
        }
    }

    private byte[] hmacSha256(String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("签名失败", e);
        }
    }
}

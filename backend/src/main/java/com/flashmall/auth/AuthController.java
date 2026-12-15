package com.flashmall.auth;

import com.flashmall.common.ApiResponse;
import com.flashmall.common.BizException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.bind.annotation.*;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final JdbcTemplate jdbc;
    private final JwtService jwtService;
    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    public AuthController(JdbcTemplate jdbc, JwtService jwtService) {
        this.jdbc = jdbc;
        this.jwtService = jwtService;
    }

    public record AuthRequest(
            @NotBlank(message = "用户名不能为空") @Size(min = 3, max = 32, message = "用户名长度3-32位") String username,
            @NotBlank(message = "密码不能为空") @Size(min = 6, max = 64, message = "密码长度至少6位") String password,
            String nickname) {}

    public record AuthResult(String token, long userId, String username, String nickname) {}

    @PostMapping("/register")
    public ApiResponse<AuthResult> register(@Valid @RequestBody AuthRequest req) {
        Integer exists = jdbc.queryForObject(
                "SELECT COUNT(1) FROM t_user WHERE username = ?", Integer.class, req.username());
        if (exists != null && exists > 0) {
            throw new BizException(400, "用户名已存在");
        }
        String nick = (req.nickname() == null || req.nickname().isBlank()) ? req.username() : req.nickname().trim();
        String hash = passwordEncoder.encode(req.password());

        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO t_user(username, password_hash, nickname, preference_profile) VALUES(?,?,?,?)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, req.username());
            ps.setString(2, hash);
            ps.setString(3, nick);
            ps.setString(4, "{\"preferredColor\":\"黑色\",\"budgetMax\":350}");
            return ps;
        }, keyHolder);
        long userId = keyHolder.getKey().longValue();

        // 新用户自动发放演示优惠券，方便导购 Agent 立即试算最优到手价
        Timestamp expireAt = Timestamp.valueOf(LocalDateTime.now().plusDays(30));
        jdbc.update("INSERT INTO t_user_coupon(user_id, coupon_id, status, expire_time) "
                + "SELECT ?, id, 'UNUSED', ? FROM t_coupon", userId, expireAt);

        String token = jwtService.createToken(userId, req.username(), nick);
        return ApiResponse.ok(new AuthResult(token, userId, req.username(), nick));
    }

    @PostMapping("/login")
    public ApiResponse<AuthResult> login(@Valid @RequestBody AuthRequest req) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, username, password_hash, nickname FROM t_user WHERE username = ?", req.username());
        if (rows.isEmpty()) {
            throw new BizException(400, "用户名或密码错误");
        }
        Map<String, Object> row = rows.getFirst();
        if (!passwordEncoder.matches(req.password(), String.valueOf(row.get("password_hash")))) {
            throw new BizException(400, "用户名或密码错误");
        }
        long userId = ((Number) row.get("id")).longValue();
        String nickname = String.valueOf(row.get("nickname"));
        String token = jwtService.createToken(userId, req.username(), nickname);
        return ApiResponse.ok(new AuthResult(token, userId, req.username(), nickname));
    }

    @GetMapping("/me")
    @RequireLogin
    public ApiResponse<UserContext.LoginUser> me() {
        return ApiResponse.ok(UserContext.get());
    }
}

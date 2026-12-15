package com.flashmall.auth;

import com.auth0.jwt.JWT;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.interfaces.DecodedJWT;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

@Service
public class JwtService {
    private final Algorithm algorithm;
    private final long expireHours;

    public JwtService(
            @Value("${flashmall.jwt.secret}") String secret,
            @Value("${flashmall.jwt.expire-hours:168}") long expireHours) {
        this.algorithm = Algorithm.HMAC256(secret);
        this.expireHours = expireHours;
    }

    public String createToken(long userId, String username, String nickname) {
        Instant now = Instant.now();
        return JWT.create()
                .withIssuer("flashmall-ai")
                .withClaim("uid", userId)
                .withClaim("username", username)
                .withClaim("nickname", nickname)
                .withIssuedAt(now)
                .withExpiresAt(now.plus(expireHours, ChronoUnit.HOURS))
                .sign(algorithm);
    }

    public UserContext.LoginUser verify(String token) {
        DecodedJWT jwt = JWT.require(algorithm)
                .withIssuer("flashmall-ai")
                .build()
                .verify(token);
        return new UserContext.LoginUser(
                jwt.getClaim("uid").asLong(),
                jwt.getClaim("username").asString(),
                jwt.getClaim("nickname").asString());
    }
}

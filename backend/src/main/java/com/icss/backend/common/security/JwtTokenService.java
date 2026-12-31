package com.icss.backend.common.security;

import com.icss.backend.common.exception.BusinessException;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Component
public class JwtTokenService {

    private final JwtProperties jwtProperties;

    public JwtTokenService(JwtProperties jwtProperties) {
        this.jwtProperties = jwtProperties;
    }

    public String createToken(UserSession session) {
        Instant now = Instant.now();
        Instant expireAt = now.plus(jwtProperties.getExpireMinutes(), ChronoUnit.MINUTES);

        return Jwts.builder()
                .subject(session.getUsername())
                .claim("uid", session.getUserId())
                .claim("displayName", session.getDisplayName())
                .claim("roles", new ArrayList<>(session.getRoles()))
                .issuedAt(Date.from(now))
                .expiration(Date.from(expireAt))
                .signWith(secretKey())
                .compact();
    }

    public UserSession parseToken(String token) {
        try {
            Claims claims = Jwts.parser()
                    .verifyWith(secretKey())
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();

            UserSession session = new UserSession();
            session.setUsername(claims.getSubject());
            session.setDisplayName(claims.get("displayName", String.class));
            Number uid = claims.get("uid", Number.class);
            session.setUserId(uid == null ? null : uid.longValue());

            Object rolesClaim = claims.get("roles");
            Set<String> roles = new HashSet<>();
            if (rolesClaim instanceof List<?> list) {
                for (Object role : list) {
                    if (role != null && StringUtils.hasText(role.toString())) {
                        roles.add(role.toString());
                    }
                }
            }
            session.setRoles(roles);
            return session;
        } catch (Exception e) {
            throw new BusinessException(4010, "invalid or expired token");
        }
    }

    private SecretKey secretKey() {
        String secret = jwtProperties.getSecret();
        if (secret == null || secret.isBlank() || secret.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalStateException("JWT_SECRET must be at least 32 UTF-8 bytes");
        }
        return Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
    }
}

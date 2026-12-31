package com.icss.backend.common.security;

import com.icss.backend.common.exception.BusinessException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.AsyncHandlerInterceptor;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

@Component
public class AuthInterceptor implements AsyncHandlerInterceptor {

    @Override
    public void afterConcurrentHandlingStarted(HttpServletRequest request,HttpServletResponse response,Object handler) {
        AuthContext.clear();
    }

    private static final Set<String> PUBLIC_PATHS = new HashSet<>(Arrays.asList(
            "/api/health",
            "/api/auth/login"
    ));

    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private org.springframework.jdbc.core.JdbcTemplate accounts;

    private final JwtTokenService jwtTokenService;
    private final InternalServiceAuthenticator internalAuthenticator;

    public AuthInterceptor(JwtTokenService jwtTokenService) {
        this(jwtTokenService, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public AuthInterceptor(JwtTokenService jwtTokenService, InternalServiceAuthenticator internalAuthenticator) {
        this.jwtTokenService = jwtTokenService;
        this.internalAuthenticator = internalAuthenticator;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (HttpMethod.OPTIONS.matches(request.getMethod())) {
            return true;
        }

        String path = request.getRequestURI();
        if (PUBLIC_PATHS.contains(path)) {
            return true;
        }

        UserSession session;
        if (handler instanceof HandlerMethod method && method.hasMethodAnnotation(InternalServiceEndpoint.class)) {
            if (internalAuthenticator == null) throw new BusinessException(4010, "internal authentication required");
            session = internalAuthenticator.authenticate(request.getHeader("X-Agent-Service-Key"), request.getHeader("X-Agent-Tool-Context"));
        } else {
            String authHeader = request.getHeader("Authorization");
            if (!StringUtils.hasText(authHeader) || !authHeader.startsWith("Bearer ")) {
                throw new BusinessException(4010, "authentication required");
            }
            String token = authHeader.substring(7).trim();
            session = jwtTokenService.parseToken(token);
            if (accounts != null) {
                var roles = accounts.queryForList("""
                        SELECT COALESCE(r.role_code,'USER') FROM sys_user u
                        LEFT JOIN sys_user_role ur ON ur.user_id=u.id LEFT JOIN sys_role r ON r.id=ur.role_id
                        WHERE u.id=? AND u.username=? AND u.is_enabled=1
                        """, String.class, session.getUserId(), session.getUsername());
                if (roles.isEmpty() || !new HashSet<>(roles).equals(session.getRoles()))
                    throw new BusinessException(4010, "账号或角色已变更，请重新登录");
            }
        }
        if (!StringUtils.hasText(session.getUsername())) {
            throw new BusinessException(4010, "authentication required");
        }
        AuthContext.set(session);

        if (handler instanceof HandlerMethod handlerMethod) {
            RequireRole requireRole = handlerMethod.getMethodAnnotation(RequireRole.class);
            if (requireRole == null) {
                requireRole = handlerMethod.getBeanType().getAnnotation(RequireRole.class);
            }
            if (requireRole != null && requireRole.value().length > 0) {
                boolean hasRole = Arrays.stream(requireRole.value())
                        .anyMatch(role -> session.getRoles().contains(role));
                if (!hasRole) {
                    throw new BusinessException(4030, "permission denied");
                }
            }
        }

        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        AuthContext.clear();
    }
}

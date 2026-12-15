package com.flashmall.auth;

import com.flashmall.common.BizException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

@Component
public class AuthInterceptor implements HandlerInterceptor {
    private final JwtService jwtService;

    public AuthInterceptor(JwtService jwtService) {
        this.jwtService = jwtService;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod method)) {
            return true;
        }
        String raw = request.getHeader("Authorization");
        String token = (raw != null && raw.startsWith("Bearer ")) ? raw.substring(7).trim() : request.getParameter("token");

        if (token != null && !token.isBlank()) {
            try {
                UserContext.set(jwtService.verify(token));
            } catch (Exception ignored) {
                UserContext.clear();
            }
        }

        boolean requireLogin = method.hasMethodAnnotation(RequireLogin.class)
                || method.getBeanType().isAnnotationPresent(RequireLogin.class);
        if (requireLogin && UserContext.get() == null) {
            throw new BizException(401, "请先登录后再操作");
        }
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        UserContext.clear();
    }
}

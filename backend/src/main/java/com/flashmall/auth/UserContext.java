package com.flashmall.auth;

/**
 * 基于 ThreadLocal 传递当前登录用户上下文，必须在拦截器 afterCompletion 中强制 clear() 防内存泄漏与线程复用串号。
 */
public final class UserContext {
    public record LoginUser(long userId, String username, String nickname) {}

    private static final ThreadLocal<LoginUser> HOLDER = new ThreadLocal<>();

    private UserContext() {}

    public static void set(LoginUser user) {
        HOLDER.set(user);
    }

    public static LoginUser get() {
        return HOLDER.get();
    }

    public static long requireUserId() {
        LoginUser user = HOLDER.get();
        if (user == null) {
            throw new com.flashmall.common.BizException(401, "未登录或登录已过期");
        }
        return user.userId();
    }

    public static void clear() {
        HOLDER.remove();
    }
}

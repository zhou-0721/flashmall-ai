package com.flashmall.common;

import org.slf4j.MDC;

public record ApiResponse<T>(int code, String message, String traceId, T data) {
    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>(0, "OK", MDC.get(TraceIdFilter.TRACE_ID_KEY), data);
    }

    public static <T> ApiResponse<T> ok(String message, T data) {
        return new ApiResponse<>(0, message, MDC.get(TraceIdFilter.TRACE_ID_KEY), data);
    }

    public static <T> ApiResponse<T> fail(int code, String message) {
        return new ApiResponse<>(code, message, MDC.get(TraceIdFilter.TRACE_ID_KEY), null);
    }
}

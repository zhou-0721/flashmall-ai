package com.flashmall.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.flashmall.agent.AgentModels.ChatTurnRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 分层对话记忆服务：
 * - 短期滑动窗口存 Redis List（未开启 Redis 时退化为本地并发列表），毫秒级读取；
 * - 持久化全部轮次到 MySQL，并在超过阈值后自动生成滚动摘要 (Rolling Summary) 控制上下文 Token 成本。
 */
@Service
public class MemoryService {
    private static final Logger log = LoggerFactory.getLogger(MemoryService.class);

    private final JdbcTemplate jdbc;
    private final boolean redisEnabled;
    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;
    private final int windowTurns;
    private final int summaryThreshold;
    private final ConcurrentHashMap<String, Deque<ChatTurnRecord>> localWindow = new ConcurrentHashMap<>();

    public MemoryService(
            JdbcTemplate jdbc,
            @Value("${flashmall.redis.enabled:false}") boolean redisEnabled,
            ObjectProvider<StringRedisTemplate> redisProvider,
            ObjectMapper objectMapper,
            @Value("${flashmall.ai.memory-window-turns:6}") int windowTurns,
            @Value("${flashmall.ai.summary-threshold-turns:10}") int summaryThreshold) {
        this.jdbc = jdbc;
        this.redisEnabled = redisEnabled;
        this.redis = redisProvider.getIfAvailable();
        this.objectMapper = objectMapper;
        this.windowTurns = windowTurns;
        this.summaryThreshold = summaryThreshold;
    }

    public List<ChatTurnRecord> getRecentTurns(String sessionId) {
        if (redisEnabled && redis != null) {
            try {
                List<String> raw = redis.opsForList().range(windowKey(sessionId), -windowTurns * 2L, -1);
                if (raw != null && !raw.isEmpty()) {
                    List<ChatTurnRecord> list = new ArrayList<>();
                    for (String s : raw) {
                        list.add(objectMapper.readValue(s, ChatTurnRecord.class));
                    }
                    return list;
                }
            } catch (Exception e) {
                log.warn("Redis memory read fallback sessionId={}", sessionId, e);
            }
        }
        Deque<ChatTurnRecord> deque = localWindow.get(sessionId);
        if (deque != null && !deque.isEmpty()) {
            synchronized (deque) {
                return new ArrayList<>(deque);
            }
        }
        return jdbc.query(
                "SELECT role, content, latency_ms FROM t_chat_message WHERE session_id = ? ORDER BY id ASC LIMIT 20",
                (rs, rowNum) -> new ChatTurnRecord(rs.getString("role"), rs.getString("content"), rs.getLong("latency_ms")),
                sessionId);
    }

    public String getRollingSummary(String sessionId) {
        List<String> list = jdbc.queryForList(
                "SELECT rolling_summary FROM t_chat_session WHERE id = ?", String.class, sessionId);
        return list.isEmpty() || list.getFirst() == null ? "" : list.getFirst();
    }

    public String getUserPreference(long userId) {
        List<String> list = jdbc.queryForList(
                "SELECT preference_profile FROM t_user WHERE id = ?", String.class, userId);
        return list.isEmpty() || list.getFirst() == null ? "{}" : list.getFirst();
    }

    public void appendTurn(long userId, String sessionId, String userQuery, String assistantReply,
                           String toolTrace, long latencyMs) {
        ensureSession(userId, sessionId);
        jdbc.update("INSERT INTO t_chat_message(session_id, role, content, tool_trace, latency_ms) VALUES(?,?,?,?,?)",
                sessionId, "user", userQuery, "", 0);
        jdbc.update("INSERT INTO t_chat_message(session_id, role, content, tool_trace, latency_ms) VALUES(?,?,?,?,?)",
                sessionId, "assistant", assistantReply, toolTrace, (int) latencyMs);
        jdbc.update("UPDATE t_chat_session SET turn_count = turn_count + 1, update_time = CURRENT_TIMESTAMP WHERE id = ?",
                sessionId);

        pushWindow(sessionId, new ChatTurnRecord("user", userQuery, 0));
        pushWindow(sessionId, new ChatTurnRecord("assistant", assistantReply, latencyMs));

        Integer turns = jdbc.queryForObject("SELECT turn_count FROM t_chat_session WHERE id = ?", Integer.class, sessionId);
        if (turns != null && turns >= summaryThreshold && turns % 4 == 0) {
            compressSummary(sessionId);
        }
    }

    private void ensureSession(long userId, String sessionId) {
        Integer count = jdbc.queryForObject("SELECT COUNT(1) FROM t_chat_session WHERE id = ?", Integer.class, sessionId);
        if (count == null || count == 0) {
            jdbc.update("INSERT INTO t_chat_session(id, user_id, rolling_summary, turn_count) VALUES(?,?,?,0)",
                    sessionId, userId, "");
        }
    }

    private void pushWindow(String sessionId, ChatTurnRecord record) {
        Deque<ChatTurnRecord> deque = localWindow.computeIfAbsent(sessionId, k -> new ArrayDeque<>());
        synchronized (deque) {
            deque.addLast(record);
            while (deque.size() > windowTurns * 2) {
                deque.removeFirst();
            }
        }
        if (redisEnabled && redis != null) {
            try {
                String key = windowKey(sessionId);
                redis.opsForList().rightPush(key, objectMapper.writeValueAsString(record));
                redis.opsForList().trim(key, -windowTurns * 2L, -1);
                redis.expire(key, Duration.ofHours(24));
            } catch (Exception ignored) {
            }
        }
    }

    private void compressSummary(String sessionId) {
        List<String> userQueries = jdbc.queryForList(
                "SELECT content FROM t_chat_message WHERE session_id = ? AND role = 'user' ORDER BY id DESC LIMIT 8",
                String.class, sessionId);
        Collections.reverse(userQueries);
        String summary = "历史核心购物诉求摘要：" + String.join("；", userQueries);
        if (summary.length() > 300) {
            summary = summary.substring(0, 300) + "...";
        }
        jdbc.update("UPDATE t_chat_session SET rolling_summary = ? WHERE id = ?", summary, sessionId);
    }

    private String windowKey(String sessionId) {
        return "flashmall:chat:window:" + sessionId;
    }
}

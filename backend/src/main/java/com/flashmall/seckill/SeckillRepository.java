package com.flashmall.seckill;

import com.flashmall.seckill.SeckillModels.SeckillItem;
import com.flashmall.seckill.SeckillModels.SeckillOrder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public class SeckillRepository {
    private final JdbcTemplate jdbc;

    private static final RowMapper<SeckillItem> ITEM_MAPPER = (rs, rowNum) -> new SeckillItem(
            rs.getLong("id"),
            rs.getString("spu_code"),
            rs.getString("title"),
            rs.getString("brand"),
            rs.getString("category"),
            rs.getString("gender"),
            rs.getString("color"),
            rs.getString("size_list"),
            rs.getString("tags"),
            rs.getString("description"),
            rs.getBigDecimal("orig_price"),
            rs.getBigDecimal("seckill_price"),
            rs.getInt("stock"),
            rs.getInt("sale_count"),
            rs.getTimestamp("start_time").toLocalDateTime(),
            rs.getTimestamp("end_time").toLocalDateTime());

    private static final RowMapper<SeckillOrder> ORDER_MAPPER = (rs, rowNum) -> new SeckillOrder(
            rs.getLong("id"),
            rs.getLong("user_id"),
            rs.getLong("item_id"),
            rs.getString("item_title"),
            rs.getBigDecimal("pay_amount"),
            rs.getObject("coupon_id") == null ? null : rs.getLong("coupon_id"),
            rs.getString("status"),
            rs.getString("trace_id"),
            rs.getTimestamp("expire_time").toLocalDateTime(),
            rs.getTimestamp("create_time").toLocalDateTime());

    public SeckillRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<SeckillItem> findAllItems() {
        return jdbc.query("SELECT * FROM t_seckill_item ORDER BY id ASC", ITEM_MAPPER);
    }

    public Optional<SeckillItem> findItemById(long itemId) {
        List<SeckillItem> list = jdbc.query("SELECT * FROM t_seckill_item WHERE id = ?", ITEM_MAPPER, itemId);
        return list.isEmpty() ? Optional.empty() : Optional.of(list.getFirst());
    }

    public int deductStockUnsafe(long itemId, int newStock) {
        return jdbc.update("UPDATE t_seckill_item SET stock = ?, sale_count = sale_count + 1 WHERE id = ?",
                newStock, itemId);
    }

    public int deductStockSafe(long itemId) {
        return jdbc.update(
                "UPDATE t_seckill_item SET stock = stock - 1, sale_count = sale_count + 1, version = version + 1 "
                        + "WHERE id = ? AND stock > 0",
                itemId);
    }

    public int restoreStock(long itemId) {
        return jdbc.update(
                "UPDATE t_seckill_item SET stock = stock + 1, sale_count = CASE WHEN sale_count > 0 THEN sale_count - 1 ELSE 0 END "
                        + "WHERE id = ?",
                itemId);
    }

    public void resetItemStock(long itemId, int stock) {
        jdbc.update("UPDATE t_seckill_item SET stock = ?, sale_count = 0 WHERE id = ?", stock, itemId);
        jdbc.update("DELETE FROM t_seckill_order WHERE item_id = ?", itemId);
    }

    public void insertOrder(long orderId, long userId, long itemId, String itemTitle,
                            BigDecimal payAmount, Long couponId, String traceId, LocalDateTime expireTime) {
        jdbc.update(
                "INSERT INTO t_seckill_order(id, user_id, item_id, item_title, pay_amount, coupon_id, status, trace_id, expire_time) "
                        + "VALUES(?,?,?,?,?,?,'CREATED',?,?)",
                orderId, userId, itemId, itemTitle, payAmount, couponId, traceId, Timestamp.valueOf(expireTime));
    }

    public Optional<SeckillOrder> findOrderById(long orderId) {
        List<SeckillOrder> list = jdbc.query("SELECT * FROM t_seckill_order WHERE id = ?", ORDER_MAPPER, orderId);
        return list.isEmpty() ? Optional.empty() : Optional.of(list.getFirst());
    }

    public List<SeckillOrder> findOrdersByUser(long userId, long afterId, int limit) {
        if (afterId <= 0) {
            return jdbc.query("SELECT * FROM t_seckill_order WHERE user_id = ? ORDER BY id DESC LIMIT ?",
                    ORDER_MAPPER, userId, limit);
        }
        // 游标分页，消除深分页 OFFSET 性能问题
        return jdbc.query("SELECT * FROM t_seckill_order WHERE user_id = ? AND id < ? ORDER BY id DESC LIMIT ?",
                ORDER_MAPPER, userId, afterId, limit);
    }

    public int markOrderPaid(long orderId, long userId) {
        return jdbc.update(
                "UPDATE t_seckill_order SET status = 'PAID', update_time = CURRENT_TIMESTAMP "
                        + "WHERE id = ? AND user_id = ? AND status = 'CREATED'",
                orderId, userId);
    }

    public int casCancelOrder(long orderId) {
        return jdbc.update(
                "UPDATE t_seckill_order SET status = 'CANCELED', active_flag = id, update_time = CURRENT_TIMESTAMP "
                        + "WHERE id = ? AND status = 'CREATED'",
                orderId);
    }

    public List<Long> findExpiredCreatedOrderIds(LocalDateTime now, int limit) {
        return jdbc.queryForList(
                "SELECT id FROM t_seckill_order WHERE status = 'CREATED' AND expire_time <= ? ORDER BY expire_time ASC LIMIT ?",
                Long.class, Timestamp.valueOf(now), limit);
    }

    public int countOrdersByItem(long itemId) {
        Integer count = jdbc.queryForObject("SELECT COUNT(1) FROM t_seckill_order WHERE item_id = ?", Integer.class, itemId);
        return count == null ? 0 : count;
    }

    public void recordDeadLetter(String streamMsgId, String payload, String reason, int attempts) {
        jdbc.update(
                "INSERT INTO t_dead_letter(stream_msg_id, payload, error_reason, attempts) VALUES(?,?,?,?)",
                streamMsgId, payload, reason.substring(0, Math.min(490, reason.length())), attempts);
    }
}

package com.flashmall.agent;

import com.flashmall.agent.AgentModels.CouponOption;
import com.flashmall.agent.AgentModels.PricePlan;
import com.flashmall.seckill.SeckillModels.SeckillItem;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * PricingAgent：查询用户可用优惠券，按品类范围与门槛自动试算“主券 + 可叠加券”最优到手价。
 */
@Service
public class PricingAgent {
    private final JdbcTemplate jdbc;

    public PricingAgent(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<CouponOption> loadUserAvailableCoupons(long userId) {
        String sql = "SELECT uc.id AS uc_id, c.id AS c_id, c.name, c.type, c.category_scope, "
                + "c.threshold_amount, c.discount_value, c.stackable "
                + "FROM t_user_coupon uc JOIN t_coupon c ON c.id = uc.coupon_id "
                + "WHERE uc.user_id = ? AND uc.status = 'UNUSED' AND uc.expire_time > CURRENT_TIMESTAMP";
        return jdbc.query(sql, (rs, rowNum) -> new CouponOption(
                rs.getLong("uc_id"),
                rs.getLong("c_id"),
                rs.getString("name"),
                rs.getString("type"),
                rs.getString("category_scope"),
                rs.getBigDecimal("threshold_amount"),
                rs.getBigDecimal("discount_value"),
                rs.getInt("stackable") == 1), userId);
    }

    public PricePlan calculateBestPrice(SeckillItem item, List<CouponOption> coupons) {
        BigDecimal base = item.seckillPrice();
        if (coupons == null || coupons.isEmpty()) {
            return new PricePlan(item.origPrice(), base, base,
                    item.origPrice().subtract(base).max(BigDecimal.ZERO), List.of());
        }

        List<CouponOption> applicable = coupons.stream()
                .filter(c -> "ALL".equalsIgnoreCase(c.categoryScope()) || item.category().equalsIgnoreCase(c.categoryScope()))
                .filter(c -> base.compareTo(c.thresholdAmount()) >= 0)
                .toList();

        // 选出最优的一张非叠加主券
        CouponOption bestMain = null;
        BigDecimal bestAfterMain = base;
        for (CouponOption c : applicable) {
            if (!c.stackable()) {
                BigDecimal candidate = applySingle(base, c);
                if (candidate.compareTo(bestAfterMain) < 0) {
                    bestAfterMain = candidate;
                    bestMain = c;
                }
            }
        }

        BigDecimal finalPrice = bestAfterMain;
        List<String> used = new ArrayList<>();
        if (bestMain != null) {
            used.add(bestMain.name());
        }

        // 再叠加符合门槛的可叠加券（如无门槛立减券）
        for (CouponOption c : applicable) {
            if (c.stackable() && finalPrice.compareTo(c.thresholdAmount()) >= 0) {
                finalPrice = applySingle(finalPrice, c);
                used.add(c.name());
            }
        }

        finalPrice = finalPrice.max(BigDecimal.ONE).setScale(2, RoundingMode.HALF_UP);
        BigDecimal saved = item.origPrice().subtract(finalPrice).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
        return new PricePlan(item.origPrice(), base, finalPrice, saved, used);
    }

    private BigDecimal applySingle(BigDecimal price, CouponOption c) {
        if ("DISCOUNT".equalsIgnoreCase(c.type())) {
            return price.multiply(c.discountValue()).setScale(2, RoundingMode.HALF_UP);
        }
        return price.subtract(c.discountValue()).max(BigDecimal.ONE).setScale(2, RoundingMode.HALF_UP);
    }
}

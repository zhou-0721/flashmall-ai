package com.flashmall.seckill;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;

/**
 * 启动自动初始化演示商品、优惠券、测试账号 (demo / 123456) 并预热秒杀库存。
 */
@Component
public class DataInitializer implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(DataInitializer.class);

    private final JdbcTemplate jdbc;
    private final SeckillService seckillService;

    public DataInitializer(JdbcTemplate jdbc, SeckillService seckillService) {
        this.jdbc = jdbc;
        this.seckillService = seckillService;
    }

    @Override
    public void run(ApplicationArguments args) {
        seedCoupons();
        seedDemoUser();
        seedItems();
        seckillService.preheatAllItems();
        log.info("FlashMall AI seed data & seckill stock preheat completed.");
    }

    private void seedCoupons() {
        Integer count = jdbc.queryForObject("SELECT COUNT(1) FROM t_coupon", Integer.class);
        if (count != null && count > 0) {
            return;
        }
        jdbc.update("INSERT INTO t_coupon(name, type, category_scope, threshold_amount, discount_value, stackable) VALUES "
                + "('满200减35全品类券', 'FULL_REDUCTION', 'ALL', 200.00, 35.00, 0),"
                + "('满300减60防晒专享券', 'FULL_REDUCTION', '防晒衣', 300.00, 60.00, 0),"
                + "('服饰88折会员券', 'DISCOUNT', 'ALL', 100.00, 0.88, 0),"
                + "('新人立减20无门槛券', 'FULL_REDUCTION', 'ALL', 0.00, 20.00, 1)");
    }

    private void seedDemoUser() {
        Integer count = jdbc.queryForObject("SELECT COUNT(1) FROM t_user WHERE username = 'demo'", Integer.class);
        if (count != null && count > 0) {
            return;
        }
        String hash = new BCryptPasswordEncoder().encode("123456");
        jdbc.update("INSERT INTO t_user(username, password_hash, nickname, preference_profile) VALUES(?,?,?,?)",
                "demo", hash, "春招演示体验官", "{\"preferredColor\":\"黑色\",\"preferredSize\":\"L\",\"budgetMax\":300}");
        Long userId = jdbc.queryForObject("SELECT id FROM t_user WHERE username = 'demo'", Long.class);
        Timestamp expireAt = Timestamp.valueOf(LocalDateTime.now().plusDays(30));
        jdbc.update("INSERT INTO t_user_coupon(user_id, coupon_id, status, expire_time) "
                + "SELECT ?, id, 'UNUSED', ? FROM t_coupon", userId, expireAt);
    }

    private void seedItems() {
        Integer count = jdbc.queryForObject("SELECT COUNT(1) FROM t_seckill_item", Integer.class);
        if (count != null && count > 0) {
            return;
        }
        Timestamp start = Timestamp.valueOf(LocalDateTime.now().minusHours(2));
        Timestamp end = Timestamp.valueOf(LocalDateTime.now().plusDays(30));

        insertItem("SPU-301S", "301S 凉感透气男士防晒衣 UPF50+ 轻薄款", "AeroWear", "防晒衣", "MALE", "黑色",
                "M,L,XL,2XL", "防晒,夏天,凉感,透气,轻薄,301S,男士,户外",
                "原纱防晒科技 UPF50+，腋下立体透气网孔，夏季通勤骑行不闷热。", "299.00", "239.00", 50, 1820, start, end);
        insertItem("SPU-302F", "302+ 女士冰丝防晒衣 显瘦短款遮阳服", "AeroWear", "防晒衣", "FEMALE", "米白",
                "S,M,L", "防晒,冰丝,夏天,显瘦,短款,302+,女士",
                "凉感冰丝面料，可拆卸大帽檐护脸设计，自带收纳袋。", "279.00", "219.00", 45, 2450, start, end);
        insertItem("SPU-501P", "501 速干冰氧男士收脚长裤 夏季休闲运动裤", "AeroWear", "长裤", "MALE", "黑色",
                "M,L,XL,2XL", "长裤,裤子,速干,夏天,凉感,运动裤,收脚,501",
                "四面弹凉感科技面料，防泼水速干，通勤与轻户外皆宜。", "329.00", "259.00", 40, 1590, start, end);
        insertItem("SPU-502P", "502 垂感阔腿防晒长裤 女士高腰凉感拖地裤", "AeroWear", "长裤", "FEMALE", "深灰",
                "S,M,L,XL", "长裤,裤子,阔腿,高腰,凉感,防晒,502",
                "高腰显腿长剪裁，轻盈垂坠抗皱，夏季空调房与户外防晒兼顾。", "319.00", "249.00", 35, 1340, start, end);
        insertItem("SPU-108T", "108 重磅抗菌纯棉短袖 T 恤 男女同款基础打底", "CoreBasic", "T恤", "UNISEX", "黑色",
                "S,M,L,XL,2XL", "T恤,短袖,纯棉,夏天,抗菌,基础款,108",
                "260g 精梳长绒棉，领口多次机洗不变形，7A 级抗菌消臭。", "129.00", "89.00", 80, 4120, start, end);
        insertItem("SPU-205J", "205 轻量防风三合一冲锋衣 户外防水硬壳外套", "PeakLab", "外套", "UNISEX", "玄黑",
                "M,L,XL,2XL", "冲锋衣,外套,防风,防水,户外,徒步,205",
                "三层压胶防水透湿膜，暴雨级防护，春秋露营登山主力装备。", "699.00", "499.00", 25, 980, start, end);
        insertItem("SPU-701H", "701 空顶大檐防晒帽 UPF50+ 可折叠发箍遮阳帽", "SunShield", "配饰", "FEMALE", "燕麦色",
                "均码", "防晒帽,遮阳帽,夏天,折叠,701,配饰",
                "13cm 加宽弧形帽檐全脸防晒，记忆发箍不压发型。", "139.00", "99.00", 60, 3210, start, end);
        insertItem("SPU-809S", "809 超轻缓震跑步鞋 透气网面运动鞋", "StridePro", "鞋靴", "MALE", "黑白",
                "40,41,42,43,44", "跑鞋,运动鞋,透气,缓震,夏天,809",
                "超临界发泡中底回弹率 72%，大网眼贾卡鞋面清凉不捂脚。", "459.00", "329.00", 30, 1120, start, end);
        insertItem("SPU-901U", "901 无痕莫代尔男士平角内裤 3 条礼盒装", "CoreBasic", "内裤", "MALE", "炭黑",
                "L,XL,2XL", "内裤,无痕,莫代尔,透气,礼盒,901",
                "80 支兰精莫代尔，一片式激光无痕腰头，干爽不卷边。", "159.00", "119.00", 100, 5600, start, end);
        insertItem("SPU-309S", "309 Pro 冰盾男士连帽防晒衣 高倍防紫外线", "AeroWear", "防晒衣", "MALE", "钛灰",
                "M,L,XL", "防晒,防晒衣,夏天,凉感,309,高倍,男士",
                "凉感系数 0.28，水洗 50 次 UPF 依然 > 50，售罄补货中演示用。", "359.00", "289.00", 0, 890, start, end);
    }

    private void insertItem(String code, String title, String brand, String category, String gender, String color,
                            String sizes, String tags, String desc, String origPrice, String seckillPrice,
                            int stock, int saleCount, Timestamp start, Timestamp end) {
        jdbc.update("INSERT INTO t_seckill_item(spu_code, title, brand, category, gender, color, size_list, tags, "
                        + "description, orig_price, seckill_price, stock, sale_count, start_time, end_time) "
                        + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                code, title, brand, category, gender, color, sizes, tags, desc,
                new BigDecimal(origPrice), new BigDecimal(seckillPrice), stock, saleCount, start, end);
    }
}

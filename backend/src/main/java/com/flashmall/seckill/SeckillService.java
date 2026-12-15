package com.flashmall.seckill;

import com.flashmall.auth.RateLimitService;
import com.flashmall.cache.TwoLevelCacheService;
import com.flashmall.common.BizException;
import com.flashmall.common.SnowflakeIdGenerator;
import com.flashmall.common.TraceIdFilter;
import com.flashmall.seckill.SeckillModels.*;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

@Service
public class SeckillService {
    private static final Logger log = LoggerFactory.getLogger(SeckillService.class);

    private final SeckillRepository repo;
    private final SeckillEngineStore engineStore;
    private final TwoLevelCacheService cacheService;
    private final RateLimitService rateLimitService;
    private final SnowflakeIdGenerator idGenerator;
    private final TransactionTemplate txTemplate;
    private final SeckillOrderWebSocketHandler wsHandler;
    private final Executor tradeExecutor;
    private final int orderExpireMinutes;
    private final double seckillRateLimitQps;

    private final Counter v2SuccessCounter;
    private final Counter v2RejectCounter;
    private final Counter rollbackCounter;

    public SeckillService(
            SeckillRepository repo,
            SeckillEngineStore engineStore,
            TwoLevelCacheService cacheService,
            RateLimitService rateLimitService,
            SnowflakeIdGenerator idGenerator,
            TransactionTemplate txTemplate,
            SeckillOrderWebSocketHandler wsHandler,
            @Qualifier("tradeExecutor") Executor tradeExecutor,
            @Value("${flashmall.seckill.order-expire-minutes:15}") int orderExpireMinutes,
            @Value("${flashmall.seckill.rate-limit-qps:200}") double seckillRateLimitQps,
            MeterRegistry meterRegistry) {
        this.repo = repo;
        this.engineStore = engineStore;
        this.cacheService = cacheService;
        this.rateLimitService = rateLimitService;
        this.idGenerator = idGenerator;
        this.txTemplate = txTemplate;
        this.wsHandler = wsHandler;
        this.tradeExecutor = tradeExecutor;
        this.orderExpireMinutes = orderExpireMinutes;
        this.seckillRateLimitQps = seckillRateLimitQps;
        this.v2SuccessCounter = meterRegistry.counter("flashmall.seckill.v2", "outcome", "accepted");
        this.v2RejectCounter = meterRegistry.counter("flashmall.seckill.v2", "outcome", "rejected");
        this.rollbackCounter = meterRegistry.counter("flashmall.seckill.rollback");
    }

    public List<SeckillItem> listItems() {
        return repo.findAllItems().stream().map(this::withRealtimeStock).toList();
    }

    public SeckillItem getItemDetail(long itemId) {
        Optional<SeckillItem> cached = cacheService.getOrLoad(
                itemCacheKey(itemId),
                SeckillItem.class,
                Duration.ofMinutes(5),
                () -> repo.findItemById(itemId).orElse(null));
        SeckillItem item = cached.orElseThrow(() -> new BizException(404, "商品不存在"));
        return withRealtimeStock(item);
    }

    public void preheatAllItems() {
        for (SeckillItem item : repo.findAllItems()) {
            engineStore.initItemStock(item.id(), item.stock());
            cacheService.evict(itemCacheKey(item.id()));
        }
    }

    /**
     * V1 原始同步秒杀（对照组）：直接查库 -> 判库存 -> 更新库 -> 写订单，无防超卖保护，用于 JMeter/内置压测直观对比。
     */
    public SeckillSubmitResult seckillV1Sync(long userId, long itemId) {
        long start = System.nanoTime();
        SeckillItem item = repo.findItemById(itemId).orElseThrow(() -> new BizException(404, "商品不存在"));
        if (item.stock() <= 0) {
            throw new BizException(409, "库存不足（V1）");
        }
        // 故意使用非原子“先查后改”，在高并发下必然暴露经典超卖缺陷
        repo.deductStockUnsafe(itemId, item.stock() - 1);
        long orderId = idGenerator.nextId();
        LocalDateTime expireAt = LocalDateTime.now().plusMinutes(orderExpireMinutes);
        try {
            repo.insertOrder(orderId, userId, itemId, item.title(), item.seckillPrice(), null,
                    MDC.get(TraceIdFilter.TRACE_ID_KEY), expireAt);
        } catch (DuplicateKeyException e) {
            throw new BizException(409, "同一商品限购一单");
        }
        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
        return new SeckillSubmitResult(orderId, "CREATED", "V1同步下单成功", elapsedMs);
    }

    /**
     * V2 高并发秒杀引擎：
     * 令牌桶限流 -> 校验商品与时间 -> Lua 原子扣库存+一人一单+入 Stream -> 立刻返回 Snowflake 订单号。
     */
    public SeckillSubmitResult seckillV2Async(long userId, long itemId) {
        return seckillV2AsyncInternal(userId, itemId, true);
    }

    private SeckillSubmitResult seckillV2AsyncInternal(long userId, long itemId, boolean applyRateLimit) {
        long start = System.nanoTime();
        if (applyRateLimit && !rateLimitService.tryAcquire("seckill:" + itemId, seckillRateLimitQps, seckillRateLimitQps)) {
            v2RejectCounter.increment();
            throw new BizException(429, "当前抢购人数过多，请稍后重试");
        }

        SeckillItem item = getItemDetail(itemId);
        LocalDateTime now = LocalDateTime.now();
        if (now.isBefore(item.startTime()) || now.isAfter(item.endTime())) {
            v2RejectCounter.increment();
            throw new BizException(400, "当前不在秒杀活动时间内");
        }

        long orderId = idGenerator.nextId();
        String traceId = MDC.get(TraceIdFilter.TRACE_ID_KEY);
        int code = engineStore.atomicDeductAndEnqueue(itemId, userId, orderId, traceId);
        if (code == SeckillEngineStore.DEDUCT_OUT_OF_STOCK) {
            v2RejectCounter.increment();
            throw new BizException(409, "手慢了，商品已抢光");
        }
        if (code == SeckillEngineStore.DEDUCT_DUPLICATE) {
            v2RejectCounter.increment();
            throw new BizException(409, "您已抢购过该商品，每人限购 1 件");
        }

        v2SuccessCounter.increment();
        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
        return new SeckillSubmitResult(orderId, "QUEUING", "抢购排队成功，正在为您极速创建订单", elapsedMs);
    }

    /**
     * 后台定时拉取 Redis Stream / 本地队列事件，在独立交易线程池中异步落库（削峰填谷）。
     */
    @Scheduled(fixedDelay = 150)
    public void consumeOrderStream() {
        List<SeckillOrderEvent> events = engineStore.pollOrderEvents(50);
        if (events.isEmpty()) {
            return;
        }
        for (SeckillOrderEvent event : events) {
            tradeExecutor.execute(() -> processOrderEvent(event));
        }
    }

    public void drainPendingOrdersSync() {
        List<SeckillOrderEvent> events;
        while (!(events = engineStore.pollOrderEvents(100)).isEmpty()) {
            for (SeckillOrderEvent event : events) {
                processOrderEvent(event);
            }
        }
    }

    private void processOrderEvent(SeckillOrderEvent event) {
        if (event.traceId() != null && !event.traceId().isBlank()) {
            MDC.put(TraceIdFilter.TRACE_ID_KEY, event.traceId());
        }
        try {
            SeckillItem item = repo.findItemById(event.itemId()).orElse(null);
            if (item == null) {
                engineStore.ackOrderEvent(event.streamMessageId());
                return;
            }
            LocalDateTime expireAt = LocalDateTime.now().plusMinutes(orderExpireMinutes);

            // 编程式本地事务（绝不在事务内发网络推送，且规避 Spring 同类自调用事务失效坑）
            Boolean created = txTemplate.execute(status -> {
                int updated = repo.deductStockSafe(event.itemId());
                if (updated != 1) {
                    return false;
                }
                repo.insertOrder(
                        event.orderId(),
                        event.userId(),
                        event.itemId(),
                        item.title(),
                        item.seckillPrice(),
                        null,
                        event.traceId(),
                        expireAt);
                return true;
            });

            if (Boolean.TRUE.equals(created)) {
                long expireEpoch = expireAt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
                engineStore.scheduleOrderExpire(event.orderId(), expireEpoch);
                cacheService.evict(itemCacheKey(event.itemId()));
                wsHandler.pushOrderUpdate(event.userId(), event.orderId(), event.itemId(),
                        "CREATED", "抢购成功！请在 " + orderExpireMinutes + " 分钟内完成支付");
            } else {
                engineStore.atomicRollback(event.itemId(), event.userId());
                wsHandler.pushOrderUpdate(event.userId(), event.orderId(), event.itemId(),
                        "FAILED", "库存不足，下单未成功");
            }
            engineStore.ackOrderEvent(event.streamMessageId());
        } catch (DuplicateKeyException dup) {
            log.warn("Idempotent duplicate order detected orderId={} userId={} itemId={}",
                    event.orderId(), event.userId(), event.itemId());
            engineStore.ackOrderEvent(event.streamMessageId());
        } catch (Exception e) {
            log.error("Async order persistence failed orderId={}", event.orderId(), e);
            repo.recordDeadLetter(event.streamMessageId(), event.toString(), e.getMessage(), 1);
            engineStore.ackOrderEvent(event.streamMessageId());
        } finally {
            MDC.clear();
        }
    }

    public SeckillOrder payOrder(long userId, long orderId) {
        int updated = repo.markOrderPaid(orderId, userId);
        if (updated != 1) {
            throw new BizException(400, "订单不存在、无权操作或已关闭");
        }
        engineStore.removeScheduledExpire(orderId);
        SeckillOrder order = repo.findOrderById(orderId).orElseThrow();
        wsHandler.pushOrderUpdate(userId, orderId, order.itemId(), "PAID", "支付成功，即将安排发货");
        return order;
    }

    public SeckillOrder cancelOrderByUser(long userId, long orderId) {
        SeckillOrder order = repo.findOrderById(orderId).orElseThrow(() -> new BizException(404, "订单不存在"));
        if (order.userId() != userId) {
            throw new BizException(403, "无权操作他人订单");
        }
        cancelOrderAndRollbackStock(orderId, "用户主动取消订单");
        return repo.findOrderById(orderId).orElseThrow();
    }

    /**
     * 超时未支付自动关单（ZSet 延迟队列为主 + MySQL 扫表兜底补偿），CAS 关单成功后 Lua 原子回补 Redis 库存。
     */
    @Scheduled(fixedDelay = 3000)
    public void closeExpiredOrders() {
        long nowMillis = System.currentTimeMillis();
        Set<Long> dueOrderIds = new LinkedHashSet<>(engineStore.pollExpiredOrderIds(nowMillis, 50));
        dueOrderIds.addAll(repo.findExpiredCreatedOrderIds(LocalDateTime.now(), 50));

        for (Long orderId : dueOrderIds) {
            cancelOrderAndRollbackStock(orderId, "超时未支付自动关单并释放库存");
        }
    }

    public boolean cancelOrderAndRollbackStock(long orderId, String reason) {
        Optional<SeckillOrder> opt = repo.findOrderById(orderId);
        if (opt.isEmpty()) {
            engineStore.removeScheduledExpire(orderId);
            return false;
        }
        SeckillOrder order = opt.get();

        // 数据库乐观锁 CAS：只有抢到 CREATED -> CANCELED 状态跃迁权（影响行数 == 1）才允许回补库存
        Boolean canceled = txTemplate.execute(status -> {
            int rows = repo.casCancelOrder(orderId);
            if (rows == 1) {
                repo.restoreStock(order.itemId());
                return true;
            }
            return false;
        });

        engineStore.removeScheduledExpire(orderId);
        if (Boolean.TRUE.equals(canceled)) {
            engineStore.atomicRollback(order.itemId(), order.userId());
            cacheService.evict(itemCacheKey(order.itemId()));
            rollbackCounter.increment();
            wsHandler.pushOrderUpdate(order.userId(), orderId, order.itemId(), "CANCELED", reason);
            log.info("Order canceled & stock rolled back orderId={} itemId={} reason={}", orderId, order.itemId(), reason);
            return true;
        }
        return false;
    }

    public List<SeckillOrder> listUserOrders(long userId, long afterId, int limit) {
        return repo.findOrdersByUser(userId, afterId, Math.min(Math.max(limit, 1), 50));
    }

    /**
     * 内置真实多线程压测工具：一键对比 V1（同步直写 DB）与 V2（Lua 原子 + Stream 异步）的 QPS、P99 与超卖情况。
     */
    public Map<String, BenchmarkResult> runCompareBenchmark(long itemId, int stock, int concurrency) {
        int safeStock = Math.min(Math.max(stock, 5), 200);
        int safeConcurrency = Math.min(Math.max(concurrency, 20), 600);

        BenchmarkResult v1 = executeBenchmark("V1_SYNC_DB", itemId, safeStock, safeConcurrency, false);
        BenchmarkResult v2 = executeBenchmark("V2_LUA_STREAM_ASYNC", itemId, safeStock, safeConcurrency, true);

        // 压测完成后恢复商品演示库存
        repo.resetItemStock(itemId, 50);
        engineStore.initItemStock(itemId, 50);
        cacheService.evict(itemCacheKey(itemId));

        Map<String, BenchmarkResult> report = new LinkedHashMap<>();
        report.put("v1", v1);
        report.put("v2", v2);
        return report;
    }

    private BenchmarkResult executeBenchmark(String mode, long itemId, int stock, int totalRequests, boolean isV2) {
        repo.resetItemStock(itemId, stock);
        engineStore.initItemStock(itemId, stock);
        cacheService.evict(itemCacheKey(itemId));

        ExecutorService pool = Executors.newFixedThreadPool(Math.min(64, totalRequests));
        CountDownLatch ready = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(totalRequests);
        AtomicInteger accepted = new AtomicInteger(0);
        ConcurrentLinkedQueue<Long> latenciesNs = new ConcurrentLinkedQueue<>();

        for (int i = 0; i < totalRequests; i++) {
            final long simUserId = 100_000L + i;
            pool.submit(() -> {
                try {
                    ready.await();
                    long t0 = System.nanoTime();
                    if (isV2) {
                        seckillV2AsyncInternal(simUserId, itemId, false);
                    } else {
                        seckillV1Sync(simUserId, itemId);
                    }
                    accepted.incrementAndGet();
                    latenciesNs.add(System.nanoTime() - t0);
                } catch (Exception ignored) {
                    // 正常拒绝（无库存/限流）也计入延迟
                } finally {
                    done.countDown();
                }
            });
        }

        long wallStart = System.nanoTime();
        ready.countDown();
        try {
            done.await(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        long wallNs = Math.max(1L, System.nanoTime() - wallStart);
        pool.shutdownNow();

        if (isV2) {
            drainPendingOrdersSync();
        }

        int dbOrders = repo.countOrdersByItem(itemId);
        int finalStock = repo.findItemById(itemId).map(SeckillItem::stock).orElse(0);
        boolean oversold = dbOrders > stock || finalStock < 0;

        List<Long> sortedMs = latenciesNs.stream().map(ns -> ns / 1_000_000L).sorted().toList();
        long avgMs = sortedMs.isEmpty() ? 0 : sortedMs.stream().mapToLong(Long::longValue).sum() / sortedMs.size();
        long p99Ms = sortedMs.isEmpty() ? 0 : sortedMs.get(Math.min(sortedMs.size() - 1, (int) (sortedMs.size() * 0.99)));
        double qps = Math.round((totalRequests * 1_000_000_000.0 / wallNs) * 10.0) / 10.0;

        return new BenchmarkResult(mode, totalRequests, stock, accepted.get(), dbOrders, finalStock,
                oversold, qps, avgMs, p99Ms);
    }

    private SeckillItem withRealtimeStock(SeckillItem item) {
        int rt = engineStore.getRealtimeStock(item.id());
        if (rt < 0) {
            return item;
        }
        return new SeckillItem(item.id(), item.spuCode(), item.title(), item.brand(), item.category(),
                item.gender(), item.color(), item.sizeList(), item.tags(), item.description(),
                item.origPrice(), item.seckillPrice(), rt, item.saleCount(), item.startTime(), item.endTime());
    }

    private String itemCacheKey(long itemId) {
        return "flashmall:item:" + itemId;
    }
}

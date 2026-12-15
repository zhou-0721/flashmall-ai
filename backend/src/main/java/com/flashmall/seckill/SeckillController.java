package com.flashmall.seckill;

import com.flashmall.auth.RequireLogin;
import com.flashmall.auth.UserContext;
import com.flashmall.cache.TwoLevelCacheService;
import com.flashmall.common.ApiResponse;
import com.flashmall.seckill.SeckillModels.*;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class SeckillController {
    private final SeckillService seckillService;
    private final TwoLevelCacheService cacheService;

    public SeckillController(SeckillService seckillService, TwoLevelCacheService cacheService) {
        this.seckillService = seckillService;
        this.cacheService = cacheService;
    }

    @GetMapping("/items")
    public ApiResponse<List<SeckillItem>> listItems() {
        return ApiResponse.ok(seckillService.listItems());
    }

    @GetMapping("/items/{id}")
    public ApiResponse<SeckillItem> getItem(@PathVariable("id") long id) {
        return ApiResponse.ok(seckillService.getItemDetail(id));
    }

    @PostMapping("/seckill/v1/{itemId}")
    @RequireLogin
    public ApiResponse<SeckillSubmitResult> seckillV1(@PathVariable("itemId") long itemId) {
        return ApiResponse.ok(seckillService.seckillV1Sync(UserContext.requireUserId(), itemId));
    }

    @PostMapping("/seckill/v2/{itemId}")
    @RequireLogin
    public ApiResponse<SeckillSubmitResult> seckillV2(@PathVariable("itemId") long itemId) {
        return ApiResponse.ok(seckillService.seckillV2Async(UserContext.requireUserId(), itemId));
    }

    @GetMapping("/orders")
    @RequireLogin
    public ApiResponse<List<SeckillOrder>> myOrders(
            @RequestParam(name = "afterId", defaultValue = "0") long afterId,
            @RequestParam(name = "limit", defaultValue = "20") int limit) {
        return ApiResponse.ok(seckillService.listUserOrders(UserContext.requireUserId(), afterId, limit));
    }

    @PostMapping("/orders/{orderId}/pay")
    @RequireLogin
    public ApiResponse<SeckillOrder> pay(@PathVariable("orderId") long orderId) {
        return ApiResponse.ok(seckillService.payOrder(UserContext.requireUserId(), orderId));
    }

    @PostMapping("/orders/{orderId}/cancel")
    @RequireLogin
    public ApiResponse<SeckillOrder> cancel(@PathVariable("orderId") long orderId) {
        return ApiResponse.ok(seckillService.cancelOrderByUser(UserContext.requireUserId(), orderId));
    }

    @PostMapping("/benchmark/seckill")
    public ApiResponse<Map<String, BenchmarkResult>> benchmark(
            @RequestParam(name = "itemId", defaultValue = "1") long itemId,
            @RequestParam(name = "stock", defaultValue = "30") int stock,
            @RequestParam(name = "concurrency", defaultValue = "200") int concurrency) {
        return ApiResponse.ok(seckillService.runCompareBenchmark(itemId, stock, concurrency));
    }

    @GetMapping("/metrics/cache")
    public ApiResponse<TwoLevelCacheService.CacheStatsSnapshot> cacheStats() {
        return ApiResponse.ok(cacheService.stats());
    }
}

package com.flashmall;

import com.flashmall.agent.AgentModels.AgentBenchmarkReport;
import com.flashmall.agent.AgentModels.EvalReport;
import com.flashmall.agent.AgentOrchestratorService;
import com.flashmall.seckill.SeckillModels.BenchmarkResult;
import com.flashmall.seckill.SeckillModels.SeckillOrder;
import com.flashmall.seckill.SeckillModels.SeckillSubmitResult;
import com.flashmall.seckill.SeckillService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class FlashMallApplicationTests {

    @Autowired
    private SeckillService seckillService;

    @Autowired
    private AgentOrchestratorService agentOrchestrator;

    @Test
    void seckillV2ShouldNeverOversellAndSupportRollback() {
        // 1. 200 并发压测对比 V1 vs V2
        Map<String, BenchmarkResult> report = seckillService.runCompareBenchmark(1L, 25, 200);
        BenchmarkResult v1 = report.get("v1");
        BenchmarkResult v2 = report.get("v2");
        System.out.println("BENCHMARK_V1=" + v1);
        System.out.println("BENCHMARK_V2=" + v2);
        assertNotNull(v2);
        assertFalse(v2.oversold(), "V2 秒杀绝不能超卖");
        assertEquals(25, v2.dbOrdersCreated(), "V2 落库订单数必须严格等于初始库存");
        assertEquals(0, v2.finalDbStock(), "V2 剩余库存必须为 0");

        // 2. 单用户下单 -> 异步落库 -> 主动取消 -> 验证库存与限购原子回滚
        SeckillSubmitResult submitted = seckillService.seckillV2Async(1L, 1L);
        assertEquals("QUEUING", submitted.status());
        seckillService.drainPendingOrdersSync();

        SeckillOrder canceled = seckillService.cancelOrderByUser(1L, submitted.orderId());
        assertEquals("CANCELED", canceled.status());

        // 回滚后同一用户可再次抢购
        SeckillSubmitResult rebuy = seckillService.seckillV2Async(1L, 1L);
        assertEquals("QUEUING", rebuy.status());
        seckillService.drainPendingOrdersSync();
        seckillService.cancelOrderByUser(1L, rebuy.orderId());
    }

    @Test
    void multiAgentEvalAndParallelSpeedupShouldPass() {
        EvalReport eval = agentOrchestrator.runAutomatedEvalSuite(1L);
        assertEquals(100.0, eval.passRatePercent(), "所有自动化评测用例应 100% 通过: " + eval.details());
        assertEquals(100.0, eval.injectionBlockRatePercent(), "Prompt 注入拦截率必须 100%");

        AgentBenchmarkReport bench = agentOrchestrator.benchmarkParallelVsSerial(1L, "预算300以内黑色男士防晒衣");
        System.out.println("AGENT_EVAL=" + eval.passedCases() + "/" + eval.totalCases()
                + " passRate=" + eval.passRatePercent() + "% injBlock=" + eval.injectionBlockRatePercent() + "%");
        System.out.println("AGENT_BENCH=" + bench);
        assertTrue(bench.parallelLatencyMs() < bench.serialLatencyMs(),
                "并行编排耗时应明显低于串行: parallel=" + bench.parallelLatencyMs() + "ms vs serial=" + bench.serialLatencyMs() + "ms");
    }
}

package com.flashmall.agent;

import com.flashmall.agent.AgentModels.*;
import com.flashmall.auth.UserContext;
import com.flashmall.common.ApiResponse;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;

@RestController
@RequestMapping("/api")
public class AgentController {
    private final AgentOrchestratorService orchestrator;
    private final MemoryService memoryService;

    public AgentController(AgentOrchestratorService orchestrator, MemoryService memoryService) {
        this.orchestrator = orchestrator;
        this.memoryService = memoryService;
    }

    @PostMapping(value = "/agent/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamChat(@RequestBody ChatRequest req) {
        long userId = UserContext.get() != null ? UserContext.get().userId() : 1L;
        return orchestrator.streamChat(userId, req.sessionId(), req.query());
    }

    @PostMapping("/agent/chat")
    public ApiResponse<AgentChatResponse> syncChat(@RequestBody ChatRequest req) {
        long userId = UserContext.get() != null ? UserContext.get().userId() : 1L;
        return ApiResponse.ok(orchestrator.syncChat(userId, req.sessionId(), req.query()));
    }

    @GetMapping("/agent/sessions/{sessionId}/history")
    public ApiResponse<List<ChatTurnRecord>> history(@PathVariable("sessionId") String sessionId) {
        return ApiResponse.ok(memoryService.getRecentTurns(sessionId));
    }

    @PostMapping("/benchmark/agent")
    public ApiResponse<AgentBenchmarkReport> benchmarkAgent(
            @RequestParam(name = "query", defaultValue = "预算300以内推荐黑色男士防晒衣并算最优到手价") String query) {
        long userId = UserContext.get() != null ? UserContext.get().userId() : 1L;
        return ApiResponse.ok(orchestrator.benchmarkParallelVsSerial(userId, query));
    }

    @PostMapping("/eval/agent")
    public ApiResponse<EvalReport> evalAgent() {
        long userId = UserContext.get() != null ? UserContext.get().userId() : 1L;
        return ApiResponse.ok(orchestrator.runAutomatedEvalSuite(userId));
    }
}

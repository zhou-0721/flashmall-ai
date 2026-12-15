# FlashMall AI — 高并发电商秒杀 × 多 Agent 智能导购全栈平台

基于 **Java 21 + Spring Boot 3 + MySQL 8 + Redis 7 (Lua / Stream / ZSet / PubSub) + Caffeine + Vue 3 + TypeScript + SSE / WebSocket** 构建的企业级高并发交易与多 Agent 智能导购全栈平台。

## 核心架构亮点

1. **高并发秒杀与防超卖引擎（V1 对照组 vs V2 生产架构）**
   - **四层防线**：分布式令牌桶限流 (`rate_limit.lua`) → **L1 Caffeine + L2 Redis 两级缓存**（Pub/Sub 广播失效、空值防穿透、互斥锁防击穿、随机 TTL 防雪崩）→ **Redis Lua 原子脚本 (`seckill_deduct.lua`)**（单条脚本原子完成库存校验 + 一人一单 + 预扣库存 + 写入 Redis Stream）→ MySQL 唯一索引 `uk_user_item` 最终幂等兜底。
   - **可靠超时关单与库存精准回补**：采用 **Redis ZSet 延迟队列 + MySQL 定时扫表补偿**，以数据库乐观锁 CAS (`WHERE status='CREATED'`) 为唯一凭证，再执行 `seckill_rollback.lua` 原子回补库存并释放限购标记，彻底规避 Redis 过期通知丢消息隐患。
   - **实时订单推送**：异步消费落库或关单后，通过 **WebSocket (`/ws/orders`)** 主动推送前端刷新状态。

2. **多 Agent 智能导购与安全护栏**
   - **物理隔离线程池**：核心交易 (`tradeExecutor`) 与 AI 慢 I/O (`aiOrchestratorExecutor`) 严格隔离，并通过 `MdcTaskDecorator` 实现 **全链路 `TraceID` 自动透传**。
   - **双路混合检索 (Hybrid Search)**：BM25 多字段加权检索 + 向量余弦相似度并行召回 → **RRF 倒数秩融合** → 三级降级兜底；内置防误召回排噪（搜“长裤”排除“内裤”）与 0 库存商品自动过滤。
   - **并行编排与 SSE 流式推送**：`CompletableFuture` 并行执行商品检索、优惠券最优叠算 (`PricingAgent`) 与对话记忆加载，单工具超时降级，基于 **SSE** 推送结构化过程事件 (`step`)、商品下单卡片 (`card`) 与逐字流式回复 (`delta`)。
   - **AI 安全与 HITL**：输入侧拦截 Prompt 注入与越权改价指令，输出侧自动脱敏手机号；写操作强制触发人工确认卡片（Human-in-the-Loop）。

## 快速启动

### 方式一：本地零依赖极速体验（默认内嵌 H2 + 原子内存引擎）
```bash
# 1. 启动后端 (8080)
cd backend
mvn spring-boot:run

# 2. 启动前端 (5173，自动代理 /api 与 /ws 到 8080)
cd frontend
npm install
npm run dev
```
访问 `http://localhost:5173`，点击右上角 **「一键演示登录 (demo / 123456)」**，即可体验多 Agent 流式导购、高并发秒杀与「一键压测评测实验室」。

### 方式二：生产模式（Docker Compose 一键拉起 MySQL 8 + Redis 7 + Qdrant + 前后端）
```bash
cd deploy
# 可选：配置真实大模型 API Key（支持通义千问 / DeepSeek / OpenAI 兼容协议）
# export FLASHMALL_AI_API_KEY=sk-xxx
docker compose up -d --build
```
访问 `http://localhost`。

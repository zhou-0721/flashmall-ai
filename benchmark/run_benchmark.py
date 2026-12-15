"""
FlashMall AI 一键压测与评测脚本：
后端启动在 http://localhost:8080 后，运行 python benchmark/run_benchmark.py 即可打印可用于简历的实测指标报告。
"""
import json
import urllib.request

BASE = "http://localhost:8080/api"


def post_json(path: str):
    req = urllib.request.Request(BASE + path, method="POST", data=b"")
    with urllib.request.urlopen(req, timeout=60) as resp:
        return json.loads(resp.read().decode("utf-8"))


def main():
    print("=== 1. 秒杀高并发对比压测 (V1 同步直写DB vs V2 Lua+Stream异步, 200并发/30库存) ===")
    sec = post_json("/benchmark/seckill?itemId=1&stock=30&concurrency=200")["data"]
    print(json.dumps(sec, ensure_ascii=False, indent=2))

    print("\n=== 2. 多 Agent 串行 vs CompletableFuture 并行编排耗时对比 ===")
    ag = post_json("/benchmark/agent")["data"]
    print(json.dumps(ag, ensure_ascii=False, indent=2))

    print("\n=== 3. 多 Agent 质量与安全护栏自动化评测集 ===")
    ev = post_json("/eval/agent")["data"]
    print(f"通过率: {ev['passRatePercent']}% ({ev['passedCases']}/{ev['totalCases']}) | "
          f"Prompt注入拦截率: {ev['injectionBlockRatePercent']}%")
    for item in ev["details"]:
        print(f"  - [{item['reason']}] {item['caseName']} ({item['latencyMs']}ms)")


if __name__ == "__main__":
    main()

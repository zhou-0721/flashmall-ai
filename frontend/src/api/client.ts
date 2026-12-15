import axios from 'axios'

export const http = axios.create({
  baseURL: '/api',
  timeout: 15000
})

http.interceptors.request.use((config) => {
  const token = localStorage.getItem('flashmall_token')
  if (token) {
    config.headers.Authorization = `Bearer ${token}`
  }
  return config
})

export interface ApiEnvelope<T> {
  code: number
  message: string
  traceId: string
  data: T
}

export interface SeckillItem {
  id: number
  spuCode: string
  title: string
  brand: string
  category: string
  gender: string
  color: string
  sizeList: string
  tags: string
  description: string
  origPrice: number
  seckillPrice: number
  stock: number
  saleCount: number
}

export interface SeckillOrder {
  id: string
  userId: number
  itemId: number
  itemTitle: string
  payAmount: number
  status: string
  traceId: string
  expireTime: string
  createTime: string
}

export interface PricePlan {
  origPrice: number
  seckillPrice: number
  bestFinalPrice: number
  savedAmount: number
  appliedCoupons: string[]
}

export interface RankedProduct {
  item: SeckillItem
  score: number
  recallStrategy: string
  realtimeStock: number
  pricePlan: PricePlan
}

export interface StreamHandlers {
  onStep: (payload: { agent: string; status: string; detail: string }) => void
  onCard: (payload: { requireOrderConfirmation: boolean; items: RankedProduct[] }) => void
  onDelta: (payload: { text: string }) => void
  onDone: (payload: { sessionId: string; traceId: string; latencyMs?: number; recallStrategy?: string; guardrailTriggered?: boolean }) => void
  onError: (msg: string) => void
}

/**
 * 基于 Fetch ReadableStream 解析后端 POST SSE 事件流（支持携带 JWT Header 与结构化多事件协议）。
 */
export async function streamAgentChat(sessionId: string, query: string, handlers: StreamHandlers): Promise<void> {
  const token = localStorage.getItem('flashmall_token')
  const resp = await fetch('/api/agent/chat/stream', {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      ...(token ? { Authorization: `Bearer ${token}` } : {})
    },
    body: JSON.stringify({ sessionId, query })
  })

  if (!resp.ok || !resp.body) {
    handlers.onError(`请求失败 (HTTP ${resp.status})`)
    return
  }

  const reader = resp.body.getReader()
  const decoder = new TextDecoder('utf-8')
  let buffer = ''

  while (true) {
    const { done, value } = await reader.read()
    if (done) break
    buffer += decoder.decode(value, { stream: true })

    const blocks = buffer.split('\n\n')
    buffer = blocks.pop() || ''

    for (const block of blocks) {
      if (!block.trim()) continue
      let eventName = 'message'
      const dataLines: string[] = []
      for (const line of block.split('\n')) {
        if (line.startsWith('event:')) {
          eventName = line.slice(6).trim()
        } else if (line.startsWith('data:')) {
          dataLines.push(line.slice(5).trim())
        }
      }
      const rawData = dataLines.join('\n')
      if (!rawData) continue
      try {
        const parsed = JSON.parse(rawData)
        if (eventName === 'step') handlers.onStep(parsed)
        else if (eventName === 'card') handlers.onCard(parsed)
        else if (eventName === 'delta') handlers.onDelta(parsed)
        else if (eventName === 'done') handlers.onDone(parsed)
        else if (eventName === 'error') handlers.onError(parsed.message || '导购流式异常')
      } catch {
        // ignore non-json heartbeat
      }
    }
  }
}

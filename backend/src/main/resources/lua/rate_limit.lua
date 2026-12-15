-- 分布式令牌桶限流 Lua 脚本
-- KEYS[1]: ratelimit:{key}
-- ARGV[1]: capacity (桶容量)
-- ARGV[2]: refillRatePerSec (每秒补充令牌数)
-- ARGV[3]: nowMillis (当前毫秒时间戳)
-- 返回值: 1=放行, 0=限流拒绝

local capacity = tonumber(ARGV[1])
local rate = tonumber(ARGV[2])
local now = tonumber(ARGV[3])

local data = redis.call('HMGET', KEYS[1], 'tokens', 'ts')
local tokens = tonumber(data[1])
local lastTs = tonumber(data[2])

if not tokens then
    tokens = capacity
    lastTs = now
else
    local delta = math.max(0, now - lastTs)
    tokens = math.min(capacity, tokens + (delta / 1000.0) * rate)
    lastTs = now
end

if tokens < 1 then
    redis.call('HMSET', KEYS[1], 'tokens', tokens, 'ts', lastTs)
    redis.call('PEXPIRE', KEYS[1], 60000)
    return 0
end

tokens = tokens - 1
redis.call('HMSET', KEYS[1], 'tokens', tokens, 'ts', lastTs)
redis.call('PEXPIRE', KEYS[1], 60000)
return 1

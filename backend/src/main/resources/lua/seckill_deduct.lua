-- 原子执行：校验库存 + 校验一人一单 + 扣减库存 + 记录已购用户 + 写入 Redis Stream
-- KEYS[1]: seckill:stock:{itemId}
-- KEYS[2]: seckill:bought:{itemId}
-- KEYS[3]: seckill:order:stream
-- ARGV[1]: userId
-- ARGV[2]: orderId (Snowflake)
-- ARGV[3]: itemId
-- ARGV[4]: traceId
-- 返回值: 0=成功, 1=库存不足, 2=重复下单

local stock = tonumber(redis.call('GET', KEYS[1]))
if (not stock) or (stock <= 0) then
    return 1
end

if redis.call('SISMEMBER', KEYS[2], ARGV[1]) == 1 then
    return 2
end

redis.call('DECR', KEYS[1])
redis.call('SADD', KEYS[2], ARGV[1])
redis.call('XADD', KEYS[3], '*',
    'orderId', ARGV[2],
    'userId', ARGV[1],
    'itemId', ARGV[3],
    'traceId', ARGV[4])
return 0

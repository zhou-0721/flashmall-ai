-- 超时关单/取消订单时原子回补 Redis 库存并释放一人一单标记
-- KEYS[1]: seckill:stock:{itemId}
-- KEYS[2]: seckill:bought:{itemId}
-- ARGV[1]: userId
-- 返回值: 1=回补成功, 0=未曾扣减无需回补

if redis.call('SREM', KEYS[2], ARGV[1]) == 1 then
    redis.call('INCR', KEYS[1])
    return 1
end
return 0

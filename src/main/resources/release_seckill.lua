local stockKey = KEYS[1]
local orderKey = KEYS[2]
local reservationKey = KEYS[3]
local releasedKey = KEYS[4]
local userId = ARGV[1]
local voucherId = ARGV[2]
local orderId = ARGV[3]
local releasedAt = ARGV[4]

if redis.call('EXISTS', releasedKey) == 1 then
    return 0
end

local state = redis.call('HGET', reservationKey, 'state')
if not state then
    return -2
end
if state == 'RELEASED' then
    redis.call('SET', releasedKey, orderId, 'EX', 2592000)
    return 0
end
if redis.call('HGET', reservationKey, 'userId') ~= userId
        or redis.call('HGET', reservationKey, 'voucherId') ~= voucherId then
    return -3
end
if redis.call('EXISTS', stockKey) == 0 then
    return -1
end

redis.call('INCR', stockKey)
redis.call('SREM', orderKey, userId)
redis.call('HSET', reservationKey, 'state', 'RELEASED', 'releasedAt', releasedAt)
redis.call('ZREM', KEYS[5], orderId)
redis.call('SET', releasedKey, orderId, 'EX', 2592000)
return 1

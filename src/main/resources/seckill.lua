local stockKey = KEYS[1]
local orderKey = KEYS[2]
local reservationKey = KEYS[3]
local unpersistedKey = KEYS[4]
local userId = ARGV[1]
local orderId = ARGV[2]
local voucherId = ARGV[3]
local acceptedAt = ARGV[4]

local stock = tonumber(redis.call('GET', stockKey))
if stock == nil then
    return -1
end
if redis.call('SISMEMBER', orderKey, userId) == 1 then
    return 2
end
if stock <= 0 then
    return 1
end

redis.call('DECR', stockKey)
redis.call('SADD', orderKey, userId)
redis.call('HSET', reservationKey,
        'orderId', orderId,
        'userId', userId,
        'voucherId', voucherId,
        'state', 'ACCEPTED',
        'acceptedAt', acceptedAt)
redis.call('ZADD', unpersistedKey, acceptedAt, orderId)
return 0

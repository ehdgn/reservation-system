-- 대기열 한 걸음: (줄 서기) → 이번 초에 들여보낼 사람 입장 → 내 상태 반환.
-- Redis는 스크립트를 통째로 하나씩 실행하므로, 서버가 여러 대여도 정한 수보다 더 들여보내지 않는다.
-- 스케줄러 대신 누군가 물어볼 때마다 실행된다. 맨 앞사람이 떠났어도 다른 사람의 조회가 줄을 움직인다.
--
-- KEYS: 1 대기줄(ZSET, 점수 = 도착 번호)  2 도착 번호  3 이번 초에 입장시킨 수(HASH)  4 예약 오픈 시각(하루 중 몇 ms째)
--       5 이번 초에 모든 가게를 합쳐 입장시킨 수(HASH)
-- ARGV: 1 회원 ID  2 가게 ID  3 지금(epoch ms)  4 지금(하루 중 몇 ms째)  5 초당 입장 수  6 입장권 수명(ms)
--       7 오픈 시각(줄 설 때만, 조회면 빈 문자열)  8 모든 가게를 합친 초당 입장 수
-- 반환: {입장권 만료 시각(없으면 0), 내 앞에 있는 사람 수(줄에 없으면 -1)}
--
-- shortcut: 입장권 키(queue:pass:{회원})를 스크립트 안에서 만든다. Redis Cluster를 쓰게 되면 키 배치를 다시 설계해야 한다

local DAY_MS = 86400000
-- 인기 가게들이 전체 몫을 다 써도 다른 가게의 줄은 조금씩 움직인다
local MIN_PER_STORE = 5
local QUEUE_TTL_SEC = 3600 -- 한 시간 동안 아무도 줄을 서지 않으면 대기줄을 지운다

local member, store = ARGV[1], ARGV[2]
local now, timeOfDay = tonumber(ARGV[3]), tonumber(ARGV[4])
local perSecond, passTtl = tonumber(ARGV[5]), tonumber(ARGV[6])

-- 서버끼리 시계가 조금 달라도 이미 지난 초로 되돌아가지 않는다 (되돌아가면 그만큼 더 들어온다)
local function admittedThisSecond(key)
    local second = math.floor(now / 1000)
    local window = redis.call('HMGET', key, 'second', 'count')
    local windowSecond, admitted = tonumber(window[1] or '0'), tonumber(window[2] or '0')
    if second > windowSecond then
        return second, 0
    end
    return windowSecond, admitted
end

local function passExpiry()
    local expiresAt = tonumber(redis.call('HGET', 'queue:pass:' .. member, store) or '0')
    return expiresAt > now and expiresAt or 0
end

if ARGV[7] ~= '' then
    redis.call('SET', KEYS[4], ARGV[7], 'EX', QUEUE_TTL_SEC)
    -- 이미 줄을 섰거나 입장권이 있으면 그대로 둔다 (새로고침해도 순서를 잃지 않고, 두 번 서지도 못한다)
    if passExpiry() == 0 and not redis.call('ZSCORE', KEYS[1], member) then
        redis.call('ZADD', KEYS[1], redis.call('INCR', KEYS[2]), member)
    end
    redis.call('EXPIRE', KEYS[1], QUEUE_TTL_SEC)
    redis.call('EXPIRE', KEYS[2], QUEUE_TTL_SEC)
end

-- 오픈 직전(입장권 수명만큼)에는 줄만 세운다. 미리 들여보내면 그 사람들이 오픈 정각에 한꺼번에 예약하러 온다.
-- 멈추기 전에 나간 입장권은 늦어도 오픈 정각에 만료된다
local openAt = tonumber(redis.call('GET', KEYS[4]) or '-1')
local untilOpen = openAt >= 0 and (openAt - timeOfDay) % DAY_MS or 0
local paused = untilOpen > 0 and untilOpen < passTtl

if not paused then
    local storeSecond, admitted = admittedThisSecond(KEYS[3])
    local totalSecond, totalAdmitted = admittedThisSecond(KEYS[5])
    local room = math.min(perSecond - admitted, tonumber(ARGV[8]) - totalAdmitted)
    room = math.max(room, math.min(MIN_PER_STORE, perSecond) - admitted)
    if room > 0 then
        local popped = redis.call('ZPOPMIN', KEYS[1], room)
        for i = 1, #popped, 2 do
            local passKey = 'queue:pass:' .. popped[i]
            redis.call('HSET', passKey, store, string.format('%.0f', now + passTtl))
            redis.call('PEXPIRE', passKey, passTtl + 60000)
        end
        if #popped > 0 then
            redis.call('HSET', KEYS[3], 'second', storeSecond, 'count', admitted + #popped / 2)
            redis.call('EXPIRE', KEYS[3], 60)
            redis.call('HSET', KEYS[5], 'second', totalSecond, 'count', totalAdmitted + #popped / 2)
            redis.call('EXPIRE', KEYS[5], 60)
        end
    end
end

return { passExpiry(), redis.call('ZRANK', KEYS[1], member) or -1 }

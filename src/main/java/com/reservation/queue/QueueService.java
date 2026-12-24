package com.reservation.queue;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;

import com.reservation.global.error.BusinessException;
import com.reservation.global.error.ErrorCode;
import com.reservation.slot.TimeSlotRepository;
import com.reservation.store.Store;
import com.reservation.store.StoreRepository;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

// 가게별 대기열 (PLAN.md 5장 ② 가용성). 한꺼번에 몰린 손님을 초당 정한 수만큼만 예약으로 들여보낸다.
// 초과 예약을 막는 건 대기열이 아니라 DB 슬롯 락이다. 대기열 데이터가 사라져도 다시 줄을 서면 될 뿐 정원은 지켜진다
//
// 제한은 두 겹이다. 가게별 제한은 한 시간대의 DB 락에 몰리는 것을, 전체 제한은 인기 가게 여러 곳이 같은 시각에 열려
// 앱 서버가 지치는 것을 막는다 (docs/load-test.md)
@Service
public class QueueService {

    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> SCRIPT = RedisScript.of(new ClassPathResource("scripts/queue.lua"), List.class);

    private final StringRedisTemplate redis;
    private final StoreRepository storeRepository;
    private final TimeSlotRepository timeSlotRepository;
    private final Clock clock;
    private final int admitPerSecond;
    private final int totalAdmitPerSecond;
    private final Duration passTtl;
    private final MeterRegistry meterRegistry;

    public QueueService(StringRedisTemplate redis, StoreRepository storeRepository, TimeSlotRepository timeSlotRepository,
                        Clock clock, MeterRegistry meterRegistry,
                        @Value("${queue.admit-per-second}") int admitPerSecond,
                        @Value("${queue.total-admit-per-second}") int totalAdmitPerSecond,
                        @Value("${queue.pass-ttl}") Duration passTtl) {
        this.redis = redis;
        this.storeRepository = storeRepository;
        this.timeSlotRepository = timeSlotRepository;
        this.clock = clock;
        this.meterRegistry = meterRegistry;
        this.admitPerSecond = admitPerSecond;
        this.totalAdmitPerSecond = totalAdmitPerSecond;
        this.passTtl = passTtl;
    }

    // 줄을 선다. 한산하면 바로 입장한다
    public QueueTicketResponse join(Long memberId, Long storeId) {
        Store store = storeRepository.findById(storeId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "가게 " + storeId));
        return run(memberId, storeId, String.valueOf(millisOfDay(store.getBookingOpenTime())));
    }

    // 몰렸을 때 가장 많이 불리는 조회라 DB를 쓰지 않고 Redis만 본다
    public QueueTicketResponse get(Long memberId, Long storeId) {
        return run(memberId, storeId, "");
    }

    // 예약 트랜잭션 밖에서 불러야 한다. 안에서 슬롯을 일반 SELECT로 먼저 읽으면 MySQL이 그 시점의 데이터를 계속 보여줘서
    // (REPEATABLE READ), 슬롯 락을 얻은 뒤에도 옛 합계를 읽고 정원을 넘길 수 있다
    public void requirePass(Long memberId, Long slotId) {
        long now = clock.millis();
        Map<Object, Object> passes = redis.opsForHash().entries("queue:pass:" + memberId);
        passes.values().removeIf(expiresAt -> Long.parseLong((String) expiresAt) <= now);
        if (passes.isEmpty()) { // 줄을 서지 않은 요청은 DB까지 가지 않고 여기서 끝난다
            throw new BusinessException(ErrorCode.QUEUE_PASS_REQUIRED, null);
        }
        Long storeId = timeSlotRepository.findStoreIdById(slotId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "슬롯 " + slotId));
        // 한산한 가게의 입장권으로 붐비는 가게를 예약하지 못하게 한다
        if (!passes.containsKey(storeId.toString())) {
            throw new BusinessException(ErrorCode.QUEUE_PASS_REQUIRED, "가게 " + storeId);
        }
    }

    private QueueTicketResponse run(Long memberId, Long storeId, String openTime) {
        String prefix = "queue:store:" + storeId;
        List<?> result = redis.execute(SCRIPT,
                List.of(prefix + ":waiting", prefix + ":seq", prefix + ":window", prefix + ":open-time", "queue:total"),
                memberId.toString(), storeId.toString(),
                String.valueOf(clock.millis()), String.valueOf(millisOfDay(LocalTime.now(clock))),
                String.valueOf(admitPerSecond), String.valueOf(passTtl.toMillis()), openTime,
                String.valueOf(totalAdmitPerSecond));
        long expiresAt = (Long) result.get(0);
        long ahead = (Long) result.get(1);

        String id = storeId + "-" + memberId;
        if (expiresAt > 0) {
            return new QueueTicketResponse(id, QueueStatus.ADMITTED, 0,
                    LocalDateTime.ofInstant(Instant.ofEpochMilli(expiresAt), clock.getZone()));
        }
        if (ahead < 0) { // 줄을 선 적이 없거나 입장권이 만료됨 → 다시 줄을 서야 한다
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "순번표 " + id);
        }
        meterRegistry.summary("queue.ahead").record(ahead);
        return new QueueTicketResponse(id, QueueStatus.WAITING, ahead, null);
    }

    private static long millisOfDay(LocalTime time) {
        return time.toNanoOfDay() / 1_000_000;
    }
}

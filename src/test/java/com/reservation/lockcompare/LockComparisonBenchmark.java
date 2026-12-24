package com.reservation.lockcompare;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import com.reservation.TestcontainersConfiguration;
import com.reservation.global.error.BusinessException;
import com.reservation.global.error.ErrorCode;
import com.reservation.member.Member;
import com.reservation.member.MemberRepository;
import com.reservation.member.Role;
import com.reservation.reservation.Reservation;
import com.reservation.reservation.ReservationRepository;
import com.reservation.slot.TimeSlot;
import com.reservation.slot.TimeSlotRepository;
import com.reservation.store.Store;
import com.reservation.store.StoreRepository;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.redisson.Redisson;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 5주차 락 방식 비교 (PLAN.md 5장). 실행: ./gradlew lockBenchmark → build/reports/lock-comparison.md
 *
 * 운영 코드는 바꾸지 않는다. 비교용 방식은 이 파일에만 있고, 카운터·버전 칸도 실험 동안만 붙였다가 뗀다.
 * 공정하게 비교하려고 모든 방식이 같은 일(슬롯 읽기 → 남은 자리 확인 → 예약 INSERT)만 한다.
 * 실제 ReservationService.hold()는 오픈 시각·중복 예약 등을 더 확인하므로 이 숫자보다 조금 느리다.
 *
 * 시나리오
 *  A. 정합성: 정원 5, 100명 동시 1건씩 → 초과 예약이 생기나
 *  B. 처리량: 자리가 사실상 무제한인 인기 슬롯 하나에 100스레드가 1000건 → TPS·응답 시간
 */
@Tag("benchmark")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class LockComparisonBenchmark {

    private static final int THREADS = 100;
    private static final int SMALL_CAPACITY = 5;           // 커넥션 풀(10)보다 작아야 경쟁이 드러난다 (2주차)
    private static final int TOTAL_REQUESTS = 1000;
    private static final int ROUNDS = 3;
    private static final int OPTIMISTIC_MAX_RETRY = 500;
    private static final Path REPORT = Path.of("build", "reports", "lock-comparison.md");

    @Autowired TransactionTemplate tx;
    @Autowired JdbcTemplate jdbc;
    @Autowired TimeSlotRepository timeSlotRepository;
    @Autowired ReservationRepository reservationRepository;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired Clock clock;
    @Autowired HikariDataSource dataSource;
    @Autowired LettuceConnectionFactory redisConnectionFactory;

    private RedissonClient redisson;
    private Long smallSlotId;
    private Long bigSlotId;
    private List<Long> memberIds;
    private final AtomicLong optimisticRetries = new AtomicLong();
    private final AtomicLong optimisticDeadlocks = new AtomicLong();

    // ---------------------------------------------------------------- 비교할 방식들

    interface Strategy {
        String name();
        boolean safe();            // 초과 예약을 막는다고 기대하는가
        void book(long memberId, long slotId) throws Exception;
    }

    private List<Strategy> strategies() {
        return List.of(
                strategy("① 락 없음", false, (m, s) ->
                        tx.executeWithoutResult(st -> reserve(timeSlotRepository.findById(s).orElseThrow(), m))),

                strategy("② DB 비관적 락 (현재 운영 방식)", true, (m, s) ->
                        tx.executeWithoutResult(st -> reserve(timeSlotRepository.findByIdForUpdate(s).orElseThrow(), m))),

                // 반정규화: 슬롯에 '예약된 인원' 칸을 두고 조건부 UPDATE 한 번으로 자리를 잡는다.
                // 비용: 취소·만료·노쇼 때마다 이 칸을 빼줘야 하고, 빠뜨리면 숫자가 실제와 어긋난다
                strategy("③ 카운터 칸 + 조건부 UPDATE", true, (m, s) -> tx.executeWithoutResult(st -> {
                    int updated = jdbc.update(
                            "UPDATE time_slots SET reserved = reserved + 1 WHERE id = ? AND reserved + 1 <= capacity", s);
                    if (updated == 0) throw new BusinessException(ErrorCode.SLOT_FULL, "counter");
                    TimeSlot slot = timeSlotRepository.findById(s).orElseThrow();
                    reservationRepository.save(Reservation.hold(memberRepository.getReferenceById(m), slot, 1, now()));
                })),

                // Redis에 '슬롯별 열쇠'를 두고, 열쇠를 가진 요청만 DB 트랜잭션을 연다.
                // 트랜잭션이 커밋된 뒤에 열쇠를 돌려줘야 한다 (먼저 풀면 다음 사람이 커밋 전 합계를 읽음)
                strategy("④ Redis 분산 락 (Redisson)", true, (m, s) -> {
                    RLock lock = redisson.getLock("lock:slot:" + s);
                    if (!lock.tryLock(30, 10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Redis 락 대기 시간 초과");
                    }
                    try {
                        tx.executeWithoutResult(st -> reserve(timeSlotRepository.findById(s).orElseThrow(), m));
                    } finally {
                        lock.unlock();
                    }
                }),

                // 낙관적 락: 잠그지 않고 일한 뒤, 슬롯 버전이 그대로일 때만 커밋. 바뀌었으면 처음부터 다시.
                // 발견: 예약 INSERT가 외래키 확인으로 슬롯 행에 공유 락을 걸고, 그 뒤 버전 UPDATE가 배타 락을 기다려서
                // 동시 요청끼리 MySQL 데드락이 난다 (JPA @Version도 INSERT → UPDATE 순서라 같다). 데드락도 충돌로 보고 재시도
                strategy("⑤ 낙관적 락 (슬롯 버전)", true, (m, s) -> {
                    for (int attempt = 0; attempt < OPTIMISTIC_MAX_RETRY; attempt++) {
                        try {
                            Boolean committed = tx.execute(st -> {
                                Long version = jdbc.queryForObject("SELECT version FROM time_slots WHERE id = ?", Long.class, s);
                                reserve(timeSlotRepository.findById(s).orElseThrow(), m);
                                if (jdbc.update("UPDATE time_slots SET version = version + 1 WHERE id = ? AND version = ?", s, version) == 0) {
                                    st.setRollbackOnly(); // 다른 요청이 먼저 바꿈 → 내 INSERT 취소 후 재시도
                                    return false;
                                }
                                return true;
                            });
                            if (Boolean.TRUE.equals(committed)) return;
                        } catch (CannotAcquireLockException deadlock) {
                            optimisticDeadlocks.incrementAndGet();
                        }
                        optimisticRetries.incrementAndGet();
                    }
                    throw new IllegalStateException("낙관적 락 재시도 " + OPTIMISTIC_MAX_RETRY + "회 초과");
                }),

                twoServerSynchronized()
        );
    }

    // 서버 2대를 흉내: 서버마다 자기 자물쇠(모니터)를 갖는다. 같은 서버 안에서만 줄이 선다
    private Strategy twoServerSynchronized() {
        Object[] serverLocks = {new Object(), new Object()};
        return strategy("⑥ synchronized (서버 2대)", false, (m, s) -> {
            synchronized (serverLocks[(int) (m % 2)]) {
                tx.executeWithoutResult(st -> reserve(timeSlotRepository.findById(s).orElseThrow(), m));
            }
        });
    }

    // 모든 방식이 공통으로 하는 일: 남은 자리 확인 → 예약 저장
    private void reserve(TimeSlot slot, long memberId) {
        LocalDateTime now = now();
        long used = reservationRepository.sumSeatedBySlotIds(List.of(slot.getId()), now).stream()
                .mapToLong(ReservationRepository.SlotUsage::getUsed).sum();
        if (used + 1 > slot.getCapacity()) {
            throw new BusinessException(ErrorCode.SLOT_FULL, "slot " + slot.getId());
        }
        reservationRepository.save(Reservation.hold(memberRepository.getReferenceById(memberId), slot, 1, now));
    }

    // ---------------------------------------------------------------- 측정

    @Test
    void compare_lock_strategies() throws Exception {
        List<Strategy> all = strategies();
        StringBuilder report = new StringBuilder(environment());

        // A. 정합성
        report.append("\n## A. 정합성 — 정원 ").append(SMALL_CAPACITY).append(", ").append(THREADS)
                .append("명 동시 1건씩 (").append(ROUNDS).append("회)\n\n")
                .append("| 방식 | 회차별 예약된 인원 | 최대 초과 인원 | 예상 못 한 오류 |\n|---|---|---|---|\n");
        Map<String, Integer> worstOverbooking = new LinkedHashMap<>();
        for (Strategy strategy : all) {
            List<Integer> booked = new ArrayList<>();
            int errors = 0;
            for (int round = 0; round < ROUNDS; round++) {
                reset();
                RunResult r = run(strategy, smallSlotId, THREADS, 1);
                booked.add(countReservations(smallSlotId));
                errors += r.errors().size();
                r.errors().stream().limit(2).forEach(e -> System.out.println("[A 오류] " + strategy.name() + ": " + e));
            }
            int worst = Math.max(0, booked.stream().mapToInt(b -> b - SMALL_CAPACITY).max().orElse(0));
            worstOverbooking.put(strategy.name(), worst);
            report.append("| ").append(strategy.name()).append(" | ").append(booked)
                    .append(" | ").append(worst).append(" | ").append(errors).append(" |\n");
        }

        // B. 처리량 — 안전하지 않은 ⑥은 제외. ①은 "락 비용"을 보기 위한 기준선으로 남긴다
        List<Strategy> measured = all.stream().filter(s -> !s.name().startsWith("⑥")).toList();
        reset();
        run(measured.get(1), bigSlotId, THREADS, TOTAL_REQUESTS / THREADS); // 워밍업 (JIT·커넥션), 결과 버림

        Map<String, List<RunResult>> results = new LinkedHashMap<>();
        Map<String, Long> retries = new LinkedHashMap<>();
        Map<String, Long> deadlocks = new LinkedHashMap<>();
        for (int round = 0; round < ROUNDS; round++) {
            for (Strategy strategy : measured) {   // 회차마다 방식을 번갈아 돌려 순서 영향을 줄인다
                reset();
                optimisticRetries.set(0);
                optimisticDeadlocks.set(0);
                RunResult r = run(strategy, bigSlotId, THREADS, TOTAL_REQUESTS / THREADS);
                results.computeIfAbsent(strategy.name(), k -> new ArrayList<>()).add(r);
                retries.merge(strategy.name(), optimisticRetries.get(), Long::sum);
                deadlocks.merge(strategy.name(), optimisticDeadlocks.get(), Long::sum);
                System.out.printf("[B] %d회차 %s: %.0f TPS, p99 %.1fms, 오류 %d%n",
                        round + 1, strategy.name(), r.tps(), r.percentileMs(0.99), r.errors().size());
                r.errors().stream().limit(2).forEach(e -> System.out.println("[B 오류] " + strategy.name() + ": " + e));
            }
        }
        report.append("\n## B. 처리량 — 인기 슬롯 하나에 ").append(THREADS).append("스레드가 ")
                .append(TOTAL_REQUESTS).append("건 (").append(ROUNDS).append("회 중앙값)\n\n")
                .append("| 방식 | TPS | p50 (ms) | p95 (ms) | p99 (ms) | 오류 | 재시도 / 그중 데드락 (회 평균) |\n|---|---|---|---|---|---|---|\n");
        results.forEach((name, runs) -> report.append(String.format("| %s | %.0f | %.1f | %.1f | %.1f | %d | %s |%n",
                name,
                median(runs.stream().mapToDouble(RunResult::tps).toArray()),
                median(runs.stream().mapToDouble(r -> r.percentileMs(0.50)).toArray()),
                median(runs.stream().mapToDouble(r -> r.percentileMs(0.95)).toArray()),
                median(runs.stream().mapToDouble(r -> r.percentileMs(0.99)).toArray()),
                runs.stream().mapToInt(r -> r.errors().size()).sum(),
                name.startsWith("⑤") ? (retries.get(name) / ROUNDS) + " / " + (deadlocks.get(name) / ROUNDS) : "-")));

        Files.createDirectories(REPORT.getParent());
        Files.writeString(REPORT, report);
        System.out.println(report);

        // 판정: 안전하다고 기대한 방식은 초과 예약 0건
        for (Strategy strategy : all) {
            if (strategy.safe()) {
                assertThat(worstOverbooking.get(strategy.name())).as(strategy.name() + " 초과 예약").isZero();
            }
        }
    }

    record RunResult(long elapsedNanos, long[] latencies, int success, int slotFull, List<String> errors) {
        double tps() {
            return success / (elapsedNanos / 1_000_000_000.0);
        }

        double percentileMs(double p) {
            long[] sorted = latencies.clone();
            Arrays.sort(sorted);
            int index = (int) Math.ceil(p * sorted.length) - 1;
            return sorted[Math.max(0, index)] / 1_000_000.0;
        }
    }

    // threads개 스레드가 출발 신호에 맞춰 동시에 시작하고, 각자 perThread건을 차례로 요청한다
    private RunResult run(Strategy strategy, long slotId, int threads, int perThread) throws InterruptedException {
        AtomicInteger success = new AtomicInteger();
        AtomicInteger slotFull = new AtomicInteger();
        Queue<String> errors = new ConcurrentLinkedQueue<>();
        long[] latencies = new long[threads * perThread];
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);

        for (int t = 0; t < threads; t++) {
            int thread = t;
            pool.submit(() -> {
                try {
                    start.await();
                    for (int i = 0; i < perThread; i++) {
                        int index = thread * perThread + i;
                        long begin = System.nanoTime();
                        try {
                            strategy.book(memberIds.get(index), slotId);
                            success.incrementAndGet();
                        } catch (BusinessException e) {
                            if (e.getErrorCode() == ErrorCode.SLOT_FULL) slotFull.incrementAndGet();
                            else errors.add(e.toString());
                        } catch (Exception e) {
                            errors.add(e.toString());
                        }
                        latencies[index] = System.nanoTime() - begin;
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            });
        }
        long begin = System.nanoTime();
        start.countDown();
        assertThat(done.await(5, TimeUnit.MINUTES)).as(strategy.name() + " 5분 안에 끝나야 함").isTrue();
        long elapsed = System.nanoTime() - begin;
        pool.shutdown();
        return new RunResult(elapsed, latencies, success.get(), slotFull.get(), List.copyOf(errors));
    }

    // ---------------------------------------------------------------- 준비·정리

    @BeforeAll
    void setUp() {
        // 실험 동안만 붙이는 칸. 운영 스키마(V1__init.sql)에는 없다. JPA 검증은 엔티티에 없는 칸을 신경 쓰지 않는다
        jdbc.execute("ALTER TABLE time_slots ADD COLUMN reserved INT NOT NULL DEFAULT 0, ADD COLUMN version BIGINT NOT NULL DEFAULT 0");

        Config config = new Config();
        config.useSingleServer().setAddress(
                "redis://" + redisConnectionFactory.getHostName() + ":" + redisConnectionFactory.getPort());
        redisson = Redisson.create(config);

        Member owner = memberRepository.save(new Member("bench-owner@test.com", "hash", "사장님", "010-0000-0000", Role.OWNER));
        Store store = storeRepository.save(Store.builder()
                .owner(owner).name("벤치 식당").address("서울").phone("02-000-0000")
                .openTime(LocalTime.of(11, 0)).closeTime(LocalTime.of(22, 0)).slotIntervalMinutes(60)
                .defaultCapacity(SMALL_CAPACITY).maxPartySize(6).depositPerPerson(5000)
                .bookingOpenDaysBefore(14).bookingOpenTime(LocalTime.of(10, 0))
                .build());
        LocalDate date = LocalDate.now(clock).plusDays(7);
        smallSlotId = timeSlotRepository.save(new TimeSlot(store, date, LocalTime.of(18, 0), SMALL_CAPACITY)).getId();
        bigSlotId = timeSlotRepository.save(new TimeSlot(store, date, LocalTime.of(19, 0), 1_000_000)).getId();

        List<Member> customers = new ArrayList<>();
        for (int i = 0; i < TOTAL_REQUESTS; i++) {
            customers.add(new Member("bench" + i + "@test.com", "hash", "손님" + i,
                    "010-1111-" + String.format("%04d", i), Role.CUSTOMER));
        }
        memberIds = memberRepository.saveAll(customers).stream().map(Member::getId).toList();
    }

    @AfterAll
    void tearDown() {
        if (redisson != null) redisson.shutdown();
        reservationRepository.deleteAllInBatch();
        timeSlotRepository.deleteAllInBatch();
        storeRepository.deleteAllInBatch();
        memberRepository.deleteAllInBatch();
        jdbc.execute("ALTER TABLE time_slots DROP COLUMN reserved, DROP COLUMN version");
    }

    private void reset() {
        jdbc.update("DELETE FROM reservations");
        jdbc.update("UPDATE time_slots SET reserved = 0, version = 0");
    }

    private int countReservations(long slotId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM reservations WHERE time_slot_id = ?", Integer.class, slotId);
    }

    private String environment() {
        return """
                # 락 방식 비교 결과

                | 항목 | 값 |
                |---|---|
                | 측정 시각 | %s |
                | DB 커넥션 풀 (Hikari 최대) | %d |
                | 요청 스레드 | %d |
                | CPU 코어 | %d |
                | Java | %s |
                | OS | %s |
                | DB / Redis | Testcontainers mysql:8.4, redis:7.4 (Docker Desktop, 같은 PC) |
                """.formatted(LocalDateTime.now(clock).withNano(0), dataSource.getMaximumPoolSize(), THREADS,
                Runtime.getRuntime().availableProcessors(), System.getProperty("java.version"),
                System.getProperty("os.name"));
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    private static double median(double[] values) {
        double[] sorted = values.clone();
        Arrays.sort(sorted);
        return sorted[sorted.length / 2];
    }

    @FunctionalInterface
    interface Booking {
        void book(long memberId, long slotId) throws Exception;
    }

    private static Strategy strategy(String name, boolean safe, Booking booking) {
        return new Strategy() {
            public String name() { return name; }
            public boolean safe() { return safe; }
            public void book(long memberId, long slotId) throws Exception { booking.book(memberId, slotId); }
        };
    }
}

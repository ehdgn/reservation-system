package com.reservation.queue;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.LongStream;

import com.reservation.ApiTestSupport;
import com.reservation.ReservationInvariants;
import com.reservation.member.Role;
import com.reservation.slot.TimeSlotRepository;
import com.reservation.store.StoreRepository;
import jakarta.servlet.http.Cookie;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

class QueueApiTest extends ApiTestSupport {

    static final LocalDate DAY = LocalDate.of(2027, 3, 8);
    static final LocalDateTime NOON = LocalDateTime.of(2027, 3, 1, 12, 0);
    static final LocalDateTime OPENS_AT = LocalDateTime.of(2027, 3, 22, 10, 0); // 4월 예약이 열리는 때 (STORE_JSON)
    static final Duration PASS_TTL = Duration.ofMinutes(5);
    static final long FIRST = 1_000_000; // 줄만 서는 가짜 회원 ID (Redis에만 있고 회원 테이블에는 없다)

    @Autowired StringRedisTemplate redis;
    @Autowired StoreRepository storeRepository;
    @Autowired TimeSlotRepository timeSlotRepository;

    Cookie owner;
    long storeId;
    long slotId;

    @BeforeEach
    void setUp() throws Exception {
        clock.setNow(LocalDateTime.of(2027, 2, 20, 12, 0));
        owner = signUpAndLogin("owner@test.com", Role.OWNER);
        storeId = createStore(owner);
        createSlots(owner, storeId, DAY, DAY).andExpect(status().isCreated());
        slotId = slotId(storeId, DAY, 7);
        clock.setNow(NOON);
    }

    @AfterEach
    void clearQueue() {
        redis.delete(redis.keys("queue:*"));
    }

    // 운영 설정 대신 초당 3명으로 줄여 순서를 확인한다
    private QueueService server() {
        return new QueueService(redis, storeRepository, timeSlotRepository, clock, new SimpleMeterRegistry(), 3, 1000, PASS_TTL);
    }

    // 인기 가게 여러 곳이 같은 시각에 열려도 모두 합쳐 정한 수만큼만 들어간다. 단, 어느 가게의 줄도 완전히 멈추지는 않는다
    @Test
    void all_stores_share_one_limit_but_no_store_is_starved() throws Exception {
        QueueService queue = new QueueService(redis, storeRepository, timeSlotRepository, clock, new SimpleMeterRegistry(), 20, 30, PASS_TTL);
        long second = createStore(owner);
        long third = createStore(owner);
        // 1초 전에 자리를 다 써서, 세 가게 모두 줄이 길게 서 있는 상태로 시작한다
        for (long m = 0; m < 60; m++) for (long store : List.of(storeId, second, third)) queue.join(FIRST + m, store);

        clock.setNow(NOON.plusSeconds(1));
        assertThat(admittedBy(queue, storeId)).as("가게 하나의 최대").isEqualTo(20);
        assertThat(admittedBy(queue, second)).as("전체에서 남은 몫").isEqualTo(10);
        assertThat(admittedBy(queue, third)).as("몫이 없어도 최소 5명").isEqualTo(5);

        clock.setNow(NOON.plusSeconds(2));
        assertThat(admittedBy(queue, third)).as("다음 초에는 다시 최대까지").isEqualTo(20);
    }

    // 맨 뒷사람이 조회하면 줄이 한 번 움직인다. 앞에 있는 사람이 줄어든 만큼이 이번에 입장한 수다
    private long admittedBy(QueueService queue, long store) {
        long before = redis.opsForZSet().zCard("queue:store:" + store + ":waiting");
        queue.get(FIRST + 59, store);
        return before - redis.opsForZSet().zCard("queue:store:" + store + ":waiting");
    }

    @Test
    void admits_a_fixed_number_per_second_in_arrival_order() {
        QueueService queue = server();
        for (long m = FIRST; m < FIRST + 8; m++) queue.join(m, storeId);

        assertThat(queue.get(FIRST + 2, storeId).status()).isEqualTo(QueueStatus.ADMITTED);
        assertThat(queue.get(FIRST + 3, storeId)).extracting("status", "ahead").containsExactly(QueueStatus.WAITING, 0L);
        assertThat(queue.join(FIRST + 7, storeId).ahead()).as("다시 줄을 서도 순서 그대로").isEqualTo(4);

        // 마지막 사람만 조회해도 앞사람들이 입장하고 줄이 움직인다 (떠난 사람이 줄을 막지 않는다)
        clock.setNow(NOON.plusSeconds(1));
        assertThat(queue.get(FIRST + 7, storeId).ahead()).isEqualTo(1);
        assertThat(queue.get(FIRST + 5, storeId).status()).isEqualTo(QueueStatus.ADMITTED);
    }

    @Test
    void two_servers_together_never_admit_more_than_the_limit() throws Exception {
        List<QueueService> servers = List.of(server(), server());
        List<Long> members = LongStream.range(FIRST, FIRST + 100).boxed().toList();

        runTogether(members.stream()
                .map(m -> (Callable<Object>) () -> servers.get((int) (m % 2)).join(m, storeId)).toList());

        long admitted = members.stream().filter(m -> server().get(m, storeId).status() == QueueStatus.ADMITTED).count();
        assertThat(admitted).isEqualTo(3);
    }

    // 오픈 직전 5분은 줄만 세운다. 미리 들여보내면 오픈 정각에 한꺼번에 예약하러 와서 대기열이 소용없다
    @Test
    void nobody_is_admitted_just_before_booking_opens() {
        QueueService queue = server();
        clock.setNow(OPENS_AT.minus(PASS_TTL).plusSeconds(1));
        for (long m = FIRST; m < FIRST + 5; m++) {
            assertThat(queue.join(m, storeId).status()).isEqualTo(QueueStatus.WAITING);
        }
        clock.setNow(OPENS_AT.minusSeconds(1));
        assertThat(queue.get(FIRST, storeId).status()).isEqualTo(QueueStatus.WAITING);

        clock.setNow(OPENS_AT);
        assertThat(queue.get(FIRST, storeId).status()).isEqualTo(QueueStatus.ADMITTED);
        assertThat(queue.get(FIRST + 3, storeId).status()).as("오픈 순간에도 초당 3명").isEqualTo(QueueStatus.WAITING);
    }

    // 여는 날이 아니면 같은 시각이어도 멈추지 않는다. 이미 열린 날짜를 예약하러 온 손님이 이유 없이 기다리게 된다
    @Test
    void other_days_are_not_paused_at_the_opening_time() {
        QueueService queue = server();
        for (LocalDateTime day : List.of(OPENS_AT.minusDays(1), OPENS_AT.plusDays(1))) {
            clock.setNow(day.minusSeconds(1));
            assertThat(queue.join(FIRST + day.getDayOfMonth(), storeId).status()).isEqualTo(QueueStatus.ADMITTED);
        }
    }

    @Test
    void reservation_needs_a_valid_pass_for_that_store() throws Exception {
        Cookie customer = signUpAndLogin("customer@test.com", Role.CUSTOMER);
        reserve(customer, 2).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.error.code").value("QUEUE_PASS_REQUIRED"));

        joinQueue(customer, createStore(owner)).andExpect(jsonPath("$.status").value("ADMITTED"));
        reserve(customer, 2).andExpect(status().isTooManyRequests()); // 다른 가게의 입장권

        joinQueue(customer, storeId).andExpect(jsonPath("$.passExpiresAt").value("2027-03-01T12:05:00"));
        clock.setNow(NOON.plus(PASS_TTL));
        reserve(customer, 2).andExpect(status().isTooManyRequests()); // 만료 정각
        clock.setNow(NOON.plus(PASS_TTL).minusSeconds(1));
        reserve(customer, 2).andExpect(status().isCreated());
    }

    @Test
    void lost_queue_data_only_means_queueing_again() throws Exception {
        Cookie customer = signUpAndLogin("customer@test.com", Role.CUSTOMER);
        joinQueue(customer, storeId).andExpect(status().isCreated());
        clearQueue();

        reserve(customer, 2).andExpect(status().isTooManyRequests());
        joinQueue(customer, storeId).andExpect(status().isCreated());
        reserve(customer, 2).andExpect(status().isCreated());
    }

    @Test
    void ticket_is_only_for_the_customer_who_queued() throws Exception {
        Cookie customer = signUpAndLogin("customer@test.com", Role.CUSTOMER);
        Cookie other = signUpAndLogin("other@test.com", Role.CUSTOMER);
        String ticketUrl = joinQueue(customer, storeId).andReturn().getResponse().getHeader("Location");

        mockMvc.perform(get(ticketUrl).cookie(customer)).andExpect(status().isOk());
        mockMvc.perform(get(ticketUrl).cookie(other)).andExpect(status().isForbidden());
        mockMvc.perform(get(ticketUrl)).andExpect(status().isUnauthorized());
        joinQueue(owner, storeId).andExpect(status().isForbidden());
        joinQueue(customer, 999_999_999).andExpect(status().isNotFound());

        clock.setNow(NOON.plus(PASS_TTL)); // 입장권이 만료되면 순번표도 없다. 다시 줄을 서야 한다
        mockMvc.perform(get(ticketUrl).cookie(customer)).andExpect(status().isNotFound());
    }

    // 입장권 확인이 예약 트랜잭션 안으로 들어가면 락을 얻고도 옛 합계를 읽어 초과 예약이 난다. 실제 요청 경로 전체로 확인한다.
    // 30명 × 4명, 정원 20 → 5건만 성공 (커넥션 풀 10보다 작아야 경쟁이 드러난다, 2주차)
    @Test
    void no_overbooking_through_the_whole_request_path() throws Exception {
        List<Cookie> customers = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            Cookie customer = signUpAndLogin("c" + i + "@test.com", Role.CUSTOMER);
            joinQueue(customer, storeId).andExpect(jsonPath("$.status").value("ADMITTED"));
            customers.add(customer);
        }

        List<Integer> statuses = runTogether(customers.stream()
                .map(c -> (Callable<Integer>) () -> reserve(c, 4).andReturn().getResponse().getStatus()).toList());

        ReservationInvariants.assertHold(jdbcTemplate, NOON);
        assertThat(statuses).filteredOn(s -> s == 201).hasSize(5);
        assertThat(statuses).filteredOn(s -> s == 409).hasSize(25);
    }

    private ResultActions reserve(Cookie who, int partySize) throws Exception {
        return mockMvc.perform(post("/api/v1/reservations").cookie(who).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"slotId":%d,"partySize":%d}
                        """.formatted(slotId, partySize)));
    }

    private static <T> List<T> runTogether(List<Callable<T>> tasks) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        List<T> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(tasks.size())) {
            List<Future<T>> futures = tasks.stream().map(task -> pool.submit(() -> {
                start.await();
                return task.call();
            })).toList();
            start.countDown();
            for (Future<T> future : futures) results.add(future.get(30, TimeUnit.SECONDS));
        }
        return results;
    }
}

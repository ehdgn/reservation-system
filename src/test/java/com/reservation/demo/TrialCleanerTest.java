package com.reservation.demo;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import com.reservation.ApiTestSupport;
import com.reservation.member.MemberRepository;
import com.reservation.member.MemberService;
import com.reservation.member.Role;
import com.reservation.reservation.ReservationRepository;
import com.reservation.slot.SlotService;
import com.reservation.slot.TimeSlotRepository;
import com.reservation.store.StoreRepository;
import com.reservation.store.StoreService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;

class TrialCleanerTest extends ApiTestSupport {

    private static final String OWNER = "demo-" + "a".repeat(32) + "@example.com";
    private static final String CUSTOMER = "demo-" + "b".repeat(32) + "@example.com";
    private static final String REAL = "real@test.com";

    @Autowired MemberRepository memberRepository;
    @Autowired MemberService memberService;
    @Autowired StoreService storeService;
    @Autowired StoreRepository storeRepository;
    @Autowired SlotService slotService;
    @Autowired TimeSlotRepository timeSlotRepository;
    @Autowired ReservationRepository reservationRepository;
    @Autowired TransactionTemplate transaction;
    @Autowired JdbcClient jdbcClient;

    TrialCleaner cleaner;
    int sampleSlots;

    // 예시 식당 8곳, 체험 사장님(예약이 든 가게), 체험 손님, 진짜 손님
    @BeforeEach
    void setUp() throws Exception {
        cleaner = new TrialCleaner(jdbcClient, transaction, clock);
        DemoData demoData = new DemoData(memberRepository, memberService, storeService, storeRepository, slotService, timeSlotRepository, reservationRepository, transaction, clock);
        demoData.fill();
        sampleSlots = count("time_slots");
        signUp(OWNER, Role.OWNER);
        signUp(CUSTOMER, Role.CUSTOMER);
        signUp(REAL, Role.CUSTOMER);
        transaction.executeWithoutResult(tx -> demoData.giveStore(id(OWNER)));
        madeAt(OWNER, 25);
        madeAt(CUSTOMER, 25);
        madeAt(REAL, 1000);
    }

    @Test
    void old_trials_disappear_with_everything_they_made() {
        long sampleStore = storeId(DemoData.OWNER_EMAIL);
        reserve(CUSTOMER, sampleStore, "CANCELED");      // 환불까지 끝난 예약
        reserve(REAL, sampleStore, "APPROVED");          // 같은 식당의 진짜 손님
        long trialReservation = jdbcTemplate.queryForObject("SELECT MIN(r.id) FROM reservations r JOIN time_slots t ON t.id = r.time_slot_id WHERE t.store_id = ?", Long.class, storeId(OWNER));
        jdbcTemplate.update("INSERT INTO notices (reservation_id, member_id, type, status, attempts, next_attempt_at, created_at, updated_at) SELECT id, member_id, 'VISIT_REMINDER', 'SENT', 1, NOW(), NOW(), NOW() FROM reservations WHERE id = ?", trialReservation);
        jdbcTemplate.update("INSERT INTO vacancy_watches (time_slot_id, member_id, party_size, created_at, updated_at) VALUES (?, ?, 2, NOW(), NOW()), (?, ?, 2, NOW(), NOW())",
                slot(sampleStore), id(CUSTOMER), slot(storeId(OWNER)), id(REAL));

        cleaner.clean();

        assertThat(jdbcTemplate.queryForList("SELECT email FROM members WHERE email NOT LIKE 'demo-guest-%'", String.class))
                .containsExactlyInAnyOrder(DemoData.OWNER_EMAIL, REAL);
        assertThat(count("members")).as("예시 사장님, 예시 손님 5명, 진짜 손님").isEqualTo(7);
        assertThat(count("stores")).isEqualTo(DemoData.STORES.size());
        assertThat(count("store_logos")).isEqualTo(DemoData.STORES.size());
        assertThat(count("time_slots")).isEqualTo(sampleSlots);
        assertThat(jdbcTemplate.queryForList("SELECT member_id FROM reservations", Long.class)).containsExactly(id(REAL));
        assertThat(count("payments")).isEqualTo(1);
        assertThat(count("notices")).isZero();
        assertThat(count("vacancy_watches")).isZero();
    }

    @Test
    void recent_trials_stay() {
        madeAt(OWNER, 23);
        madeAt(CUSTOMER, 23);
        cleaner.clean();
        assertThat(exists(OWNER)).isTrue();
        assertThat(exists(CUSTOMER)).isTrue();
    }

    // 기록을 지우면 돈을 돌려주지 못한다
    @ParameterizedTest
    @ValueSource(strings = {"APPROVING", "REFUND_PENDING", "REFUNDING", "REFUND_FAILED"})
    void a_trial_with_an_unfinished_payment_stays_until_it_ends(String status) {
        reserve(CUSTOMER, storeId(DemoData.OWNER_EMAIL), status);
        cleaner.clean();
        assertThat(exists(CUSTOMER)).isTrue();
        assertThat(exists(OWNER)).as("다른 계정은 정리한다").isFalse();

        jdbcTemplate.update("UPDATE payments SET status = 'CANCELED'");
        cleaner.clean();
        assertThat(exists(CUSTOMER)).isFalse();
    }

    // 체험 가게도 주소를 알면 예약할 수 있다
    @Test
    void a_trial_store_booked_by_a_real_customer_stays() {
        reserve(REAL, storeId(OWNER), "APPROVED");
        int before = count("reservations");
        cleaner.clean();
        assertThat(exists(OWNER)).isTrue();
        assertThat(exists(CUSTOMER)).isFalse();
        assertThat(count("reservations")).isEqualTo(before);
    }

    @Test
    void two_servers_cleaning_at_once_do_not_fail() throws Exception {
        for (int i = 0; i < 20; i++) {
            String email = "demo-%032x@example.com".formatted(i);
            jdbcTemplate.update("INSERT INTO members (email, password_hash, name, phone, role, created_at, updated_at) VALUES (?, 'x', '체험 손님', '010-0000-0000', 'CUSTOMER', ?, NOW())",
                    email, LocalDateTime.now(clock).minusDays(2));
        }
        CyclicBarrier start = new CyclicBarrier(2);
        Callable<Void> server = () -> {
            start.await();
            cleaner.clean();
            return null;
        };
        try (ExecutorService servers = Executors.newFixedThreadPool(2)) {
            for (Future<Void> result : servers.invokeAll(List.of(server, server))) result.get();
        }
        assertThat(count("members")).isEqualTo(7);
        assertThat(count("stores")).isEqualTo(DemoData.STORES.size());
    }

    private void reserve(String email, long storeId, String paymentStatus) {
        jdbcTemplate.update("INSERT INTO reservations (member_id, time_slot_id, party_size, status, deposit_amount, hold_expires_at, created_at, updated_at) VALUES (?, ?, 2, 'CONFIRMED', 10000, NOW(), NOW(), NOW())",
                id(email), slot(storeId));
        jdbcTemplate.update("INSERT INTO payments (reservation_id, order_id, tid, status, amount, created_at, updated_at) SELECT MAX(id), UUID(), UUID(), ?, 10000, NOW(), NOW() FROM reservations", paymentStatus);
    }

    private void madeAt(String email, int hoursAgo) {
        jdbcTemplate.update("UPDATE members SET created_at = ? WHERE email = ?", LocalDateTime.now(clock).minusHours(hoursAgo), email);
    }

    private long id(String email) {
        return memberRepository.findByEmail(email).orElseThrow().getId();
    }

    private boolean exists(String email) {
        return memberRepository.existsByEmail(email);
    }

    private long storeId(String ownerEmail) {
        return storeService.listByOwner(id(ownerEmail)).getFirst().id();
    }

    private long slot(long storeId) {
        return jdbcTemplate.queryForObject("SELECT MAX(id) FROM time_slots WHERE store_id = ?", Long.class, storeId);
    }

    private int count(String table) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }
}

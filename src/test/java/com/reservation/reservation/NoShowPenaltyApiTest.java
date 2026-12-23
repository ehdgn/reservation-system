package com.reservation.reservation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.reservation.ApiTestSupport;
import com.reservation.member.Role;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

// 최근 90일 노쇼 2회 → 30일 예약 제한 (PLAN.md 4장)
class NoShowPenaltyApiTest extends ApiTestSupport {

    static final LocalDate TODAY = LocalDate.of(2027, 3, 8);
    static final LocalDateTime NOW = TODAY.atTime(20, 0); // 오늘 18:00 예약이 이미 시작된 시각

    @Autowired ReservationService reservationService;

    Cookie owner;
    Cookie customer;
    long ownerId;
    long customerId;
    long storeId;

    @BeforeEach
    void setUp() throws Exception {
        clock.setNow(NOW);
        owner = signUpAndLogin("owner@test.com", Role.OWNER);
        customer = signUpAndLogin("customer@test.com", Role.CUSTOMER);
        ownerId = memberId("owner@test.com");
        customerId = memberId("customer@test.com");
        storeId = createStore(owner);
    }

    @Test
    void second_no_show_blocks_booking_for_30_days() throws Exception {
        long first = confirmed(TODAY.minusDays(1));
        long second = confirmed(TODAY);
        long upcoming = confirmed(TODAY.plusDays(3));

        mark(first, "NO_SHOW");
        assertThat(restrictedUntil()).as("한 번은 봐준다").isNull();

        mark(second, "NO_SHOW");
        assertThat(restrictedUntil()).isEqualTo(NOW.plusDays(30));

        book(NOW).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("RESERVATION_RESTRICTED"));
        assertThat(statusOf(upcoming)).as("이미 결제한 예약은 그대로").isEqualTo("CONFIRMED");

        book(NOW.plusDays(30).minusSeconds(1)).andExpect(status().isForbidden());
        book(NOW.plusDays(30)).andExpect(status().isCreated());
    }

    @Test
    void fixing_a_wrong_no_show_lifts_the_restriction() throws Exception {
        long wrong = confirmed(TODAY.minusDays(1));
        mark(wrong, "NO_SHOW");
        mark(confirmed(TODAY), "NO_SHOW");

        mark(wrong, "VISITED");

        assertThat(restrictedUntil()).isNull();
        book(NOW).andExpect(status().isCreated());
    }

    // 노쇼 3번 중 마지막 하나만 잘못이면, 앞의 두 번으로 받은 제한은 원래 날짜까지 그대로다
    @Test
    void fixing_one_of_three_keeps_the_earlier_restriction() throws Exception {
        mark(confirmed(TODAY.minusDays(1)), "NO_SHOW");
        mark(confirmed(TODAY), "NO_SHOW");
        clock.setNow(NOW.plusDays(5));
        long wrong = confirmed(TODAY.plusDays(5));
        mark(wrong, "NO_SHOW");
        assertThat(restrictedUntil()).isEqualTo(NOW.plusDays(35));

        mark(wrong, "VISITED");

        assertThat(restrictedUntil()).isEqualTo(NOW.plusDays(30));
    }

    @Test
    void visits_are_not_counted() throws Exception {
        mark(confirmed(TODAY.minusDays(1)), "VISITED");
        mark(confirmed(TODAY), "NO_SHOW");

        assertThat(restrictedUntil()).isNull();
    }

    @Test
    void no_show_exactly_90_days_ago_counts() throws Exception {
        noShow(TODAY.minusDays(90));

        mark(confirmed(TODAY), "NO_SHOW");

        assertThat(restrictedUntil()).isEqualTo(NOW.plusDays(30));
    }

    @Test
    void no_show_older_than_90_days_does_not_count() throws Exception {
        noShow(TODAY.minusDays(91));

        mark(confirmed(TODAY), "NO_SHOW");

        assertThat(restrictedUntil()).isNull();
    }

    // 이미 센 노쇼 2건이 있을 때, 사장님이 아주 오래된 예약을 뒤늦게 노쇼로 처리해도 벌이 새로 시작되지 않는다
    @Test
    void marking_an_old_reservation_late_does_not_start_a_new_penalty() throws Exception {
        noShow(TODAY.minusDays(40));
        noShow(TODAY.minusDays(41));

        mark(confirmed(TODAY.minusDays(100)), "NO_SHOW");

        assertThat(restrictedUntil()).isNull();
    }

    // 서로 다른 예약 두 건을 동시에 노쇼 처리. 서로를 못 보면 둘 다 "1번째"로 세어 제한이 걸리지 않는다
    @RepeatedTest(10)
    void two_no_shows_at_the_same_time_still_restrict() throws Exception {
        List<Long> ids = List.of(confirmed(TODAY.minusDays(1)), confirmed(TODAY));
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            List<Future<?>> results = new ArrayList<>();
            for (Long id : ids) {
                results.add(pool.submit(() -> {
                    start.await();
                    return reservationService.changeStatus(ownerId, id, ReservationStatus.NO_SHOW);
                }));
            }
            start.countDown();
            for (Future<?> result : results) result.get(30, TimeUnit.SECONDS);
        }

        assertThat(restrictedUntil()).isEqualTo(NOW.plusDays(30));
    }

    // 지난 날짜의 예약은 API로 만들 수 없어서 DB에 직접 넣는다
    private long confirmed(LocalDate date) {
        jdbcTemplate.update("""
                INSERT INTO time_slots (store_id, slot_date, start_time, capacity, created_at, updated_at)
                VALUES (?, ?, '18:00', 20, ?, ?)""", storeId, date, NOW, NOW);
        long slotId = jdbcTemplate.queryForObject(
                "SELECT id FROM time_slots WHERE store_id = ? AND slot_date = ?", Long.class, storeId, date);
        jdbcTemplate.update("""
                INSERT INTO reservations (member_id, time_slot_id, party_size, status, deposit_amount, hold_expires_at, created_at, updated_at)
                VALUES (?, ?, 2, 'CONFIRMED', 10000, ?, ?, ?)""", customerId, slotId, NOW, NOW, NOW);
        return jdbcTemplate.queryForObject("SELECT id FROM reservations WHERE time_slot_id = ?", Long.class, slotId);
    }

    private void noShow(LocalDate date) {
        jdbcTemplate.update("UPDATE reservations SET status = 'NO_SHOW' WHERE id = ?", confirmed(date));
    }

    private void mark(long reservationId, String target) throws Exception {
        mockMvc.perform(patch("/api/v1/reservations/" + reservationId).cookie(owner).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"status":"%s"}
                                """.formatted(target)))
                .andExpect(status().isOk());
    }

    // 그 시각의 이틀 뒤 11:00 자리를 예약해 본다
    private ResultActions book(LocalDateTime at) throws Exception {
        clock.setNow(at);
        LocalDate date = at.toLocalDate().plusDays(2);
        createSlots(owner, storeId, date, date); // 같은 날짜로 다시 부르면 409지만 슬롯은 이미 있으므로 괜찮다
        joinQueue(customer, storeId).andExpect(status().isCreated());
        return mockMvc.perform(post("/api/v1/reservations").cookie(customer).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"slotId":%d,"partySize":2}
                        """.formatted(slotId(storeId, date, 0))));
    }

    private LocalDateTime restrictedUntil() {
        return jdbcTemplate.queryForObject("SELECT restricted_until FROM members WHERE id = ?", LocalDateTime.class, customerId);
    }

    private String statusOf(long reservationId) {
        return jdbcTemplate.queryForObject("SELECT status FROM reservations WHERE id = ?", String.class, reservationId);
    }

    private long memberId(String email) {
        return jdbcTemplate.queryForObject("SELECT id FROM members WHERE email = ?", Long.class, email);
    }
}

package com.reservation.vacancy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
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
import com.reservation.notice.FakeMailSender;
import com.reservation.member.Role;
import com.reservation.notice.NoticeService;
import com.reservation.reservation.ReservationService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.test.web.servlet.ResultActions;

// 빈자리 알림: 자리가 어떻게 났든 알리고, 앉을 수 없는 손님에게는 알리지 않고, 한 번만
class VacancyWatchTest extends ApiTestSupport {

    static final LocalDate DAY = LocalDate.of(2027, 3, 8); // 월요일
    static final LocalDateTime NOW = LocalDateTime.of(2027, 3, 1, 12, 0);

    @Autowired VacancyWatchService vacancyWatchService;
    @Autowired ReservationService reservationService;
    @Autowired NoticeService noticeService;
    @Autowired FakeMailSender mail;

    Cookie owner;
    Cookie waiter;
    long waiterId;
    long guestId;
    long storeId;
    long slotId;
    long booked;

    // 18:00 정원 4명을 guest가 모두 예약했다
    @BeforeEach
    void setUp() throws Exception {
        mail.reset();
        clock.setNow(NOW);
        owner = signUpAndLogin("owner@test.com", Role.OWNER);
        waiter = signUpAndLogin("waiter@test.com", Role.CUSTOMER);
        waiterId = memberId("waiter@test.com");
        signUp("guest@test.com", Role.CUSTOMER);
        guestId = memberId("guest@test.com");
        storeId = createStore(owner);
        createSlots(owner, storeId, DAY, DAY).andExpect(status().isCreated());
        slotId = slotId(storeId, DAY, 7);
        jdbcTemplate.update("UPDATE time_slots SET capacity = 4 WHERE id = ?", slotId);
        booked = reservationService.hold(guestId, slotId, 4);
    }

    @Test
    void cancellation_notifies_once_and_ends_the_watch() throws Exception {
        confirm(booked);
        watch(waiter, 2).andExpect(status().isNoContent());
        sweep();
        assertNotified();

        cancel("guest@test.com", booked);
        sweep();
        sweep();

        assertNotified(waiterId);
        assertThat(watches()).isZero();
        mockMvc.perform(get("/api/v1/notices").cookie(waiter))
                .andExpect(jsonPath("$.content[0].title").value("테스트 식당 3월 8일 (월) 18:00 자리가 났어요"))
                .andExpect(jsonPath("$.content[0].link").value("/stores/" + storeId + "?date=2027-03-08"));
        noticeService.sendPending();
        SimpleMailMessage message = mail.sent.getFirst();
        assertThat(message.getTo()).containsExactly("waiter@test.com");
        assertThat(message.getText()).contains("예약하기: ", "/stores/" + storeId + "?date=2027-03-08").doesNotContain("인원", "null");
    }

    // 만료 정리 작업이 돌기 전이라도 자리는 만료 시각에 이미 났다
    @Test
    void unpaid_hold_running_out_notifies_without_any_request() throws Exception {
        watch(waiter, 2);
        clock.setNow(NOW.plusMinutes(10));
        sweep();
        assertNotified(waiterId);
    }

    @Test
    void owner_adding_seats_notifies_only_parties_that_fit() throws Exception {
        signUp("big@test.com", Role.CUSTOMER);
        confirm(booked);
        watch(waiter, 2);
        vacancyWatchService.watch(memberId("big@test.com"), slotId, 3);

        jdbcTemplate.update("UPDATE time_slots SET capacity = 6 WHERE id = ?", slotId);
        sweep();
        assertNotified(waiterId);
        jdbcTemplate.update("UPDATE time_slots SET capacity = 7 WHERE id = ?", slotId);
        sweep();
        assertNotified(waiterId, memberId("big@test.com"));
    }

    // 자리가 비어도 예약할 수 없는 날이면 알리지 않는다. 다시 열면 그때 알린다
    @Test
    void closed_day_does_not_notify_until_reopened() throws Exception {
        watch(waiter, 2);
        clock.setNow(NOW.plusMinutes(10));
        jdbcTemplate.update("INSERT INTO store_holidays VALUES (?, ?)", storeId, DAY);
        sweep();
        assertNotified();
        jdbcTemplate.update("DELETE FROM store_holidays");
        sweep();
        assertNotified(waiterId);
    }

    @Test
    void seats_before_booking_opens_do_not_notify() throws Exception {
        clock.setNow(LocalDateTime.of(2027, 2, 22, 9, 59));
        jdbcTemplate.update("DELETE FROM reservations");
        watch(waiter, 2);
        sweep();
        assertNotified();
        clock.setNow(LocalDateTime.of(2027, 2, 22, 10, 0));
        sweep();
        assertNotified(waiterId);
    }

    // 신청한 뒤 직접 예약했다가 취소하면, 자기가 내놓은 자리를 알려주게 된다
    @Test
    void my_own_cancellation_does_not_notify_me() throws Exception {
        watch(waiter, 2);
        clock.setNow(NOW.plusMinutes(10));
        long mine = reservationService.hold(waiterId, slotId, 2);
        cancel("waiter@test.com", mine);
        sweep();
        assertNotified();
        assertThat(vacancyWatchService.mine(waiterId)).isEmpty();

        clock.setNow(NOW.plusMinutes(11)); // 다시 신청하면 새 신청이다
        watch(waiter, 2);
        sweep();
        assertNotified(waiterId);
    }

    @Test
    void started_slot_does_not_notify_and_is_cleaned_up_later() throws Exception {
        watch(waiter, 2);
        clock.setNow(DAY.atTime(18, 0));
        sweep();
        assertNotified();
        vacancyWatchService.deletePast();
        assertThat(watches()).isEqualTo(1);
        clock.setNow(DAY.plusDays(1).atTime(0, 10));
        vacancyWatchService.deletePast();
        assertThat(watches()).isZero();
    }

    @Test
    void late_mail_is_not_sent() throws Exception {
        watch(waiter, 2);
        clock.setNow(NOW.plusMinutes(10));
        sweep();
        clock.setNow(NOW.plusMinutes(21));
        noticeService.sendPending();
        assertThat(mail.sent).isEmpty();
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM notices", String.class)).isEqualTo("SKIPPED");
    }

    @Test
    void only_valid_requests_from_customers_are_accepted() throws Exception {
        String path = "/api/v1/slots/" + slotId + "/vacancy-watch";
        mockMvc.perform(put(path).with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"partySize\":2}"))
                .andExpect(status().isUnauthorized());
        watch(owner, 2).andExpect(status().isForbidden());
        watch(waiter, 0).andExpect(status().isBadRequest());
        watch(waiter, 7).andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("PARTY_SIZE_EXCEEDED"));
        watch(login("guest@test.com", PASSWORD), 2).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("DUPLICATE_RESERVATION"));
        mockMvc.perform(put("/api/v1/slots/0/vacancy-watch").cookie(waiter).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"partySize\":2}")).andExpect(status().isNotFound());
        clock.setNow(DAY.atTime(18, 0));
        watch(waiter, 2).andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("SLOT_CLOSED"));
        assertThat(watches()).isZero();
    }

    @Test
    void watching_again_changes_the_party_and_unwatching_removes_only_mine() throws Exception {
        signUp("other@test.com", Role.CUSTOMER);
        vacancyWatchService.watch(memberId("other@test.com"), slotId, 2);
        watch(waiter, 2);
        watch(waiter, 3).andExpect(status().isNoContent());
        assertThat(vacancyWatchService.mine(waiterId)).singleElement().extracting(VacancyWatchResponse::partySize).isEqualTo(3);

        mockMvc.perform(delete("/api/v1/slots/" + slotId + "/vacancy-watch").cookie(waiter).with(csrf())).andExpect(status().isNoContent());
        assertThat(vacancyWatchService.mine(waiterId)).isEmpty();
        assertThat(watches()).isEqualTo(1);
    }

    @Test
    void pages_show_what_i_am_waiting_for() throws Exception {
        watch(waiter, 3);
        mockMvc.perform(get("/stores/" + storeId).param("date", DAY.toString()).cookie(waiter))
                .andExpect(content().string(containsString("data-remaining=\"0\" data-watching=\"3\"")));
        mockMvc.perform(get("/stores/" + storeId).param("date", DAY.toString()))
                .andExpect(status().isOk()).andExpect(content().string(not(containsString("data-watching"))));
        mockMvc.perform(get("/notices").cookie(waiter))
                .andExpect(content().string(allOf(containsString("테스트 식당 3월 8일 (월) 18:00, 3명"), containsString("data-unwatch=\"" + slotId + "\""))));
    }

    // 서버 8대가 같은 순간에 빈자리를 발견해도 손님마다 한 번, 그사이 다른 손님이 예약해도 데드락이 없다
    @Test
    void many_servers_notify_each_customer_once_while_others_book() throws Exception {
        List<Long> waiters = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            signUp("w" + i + "@test.com", Role.CUSTOMER);
            waiters.add(memberId("w" + i + "@test.com"));
            vacancyWatchService.watch(waiters.get(i), slotId, 2);
        }
        clock.setNow(NOW.plusMinutes(10));
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(10)) {
            for (int i = 0; i < 8; i++) results.add(pool.submit(() -> { start.await(); sweep(); return null; }));
            for (long member : List.of(waiterId, guestId)) {
                results.add(pool.submit(() -> { start.await(); return reservationService.hold(member, slotId, 1); }));
            }
            start.countDown();
            for (Future<?> result : results) result.get(30, TimeUnit.SECONDS);
        }
        assertNotified(waiters.toArray(Long[]::new));
        assertThat(watches()).isZero();
    }

    private void sweep() {
        vacancyWatchService.notifyVacancies();
    }

    private ResultActions watch(Cookie who, int partySize) throws Exception {
        return mockMvc.perform(put("/api/v1/slots/" + slotId + "/vacancy-watch").cookie(who).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"partySize\":" + partySize + "}"));
    }

    private void confirm(long reservationId) {
        jdbcTemplate.update("UPDATE reservations SET status = 'CONFIRMED' WHERE id = ?", reservationId);
    }

    private void cancel(String email, long reservationId) throws Exception {
        mockMvc.perform(patch("/api/v1/reservations/" + reservationId).cookie(login(email, PASSWORD)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"CANCELED\"}")).andExpect(status().isOk());
    }

    private void assertNotified(Long... memberIds) {
        assertThat(jdbcTemplate.queryForList("SELECT member_id FROM notices WHERE type = 'VACANCY'", Long.class))
                .containsExactlyInAnyOrder(memberIds);
    }

    private int watches() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM vacancy_watches", Integer.class);
    }

    private long memberId(String email) {
        return jdbcTemplate.queryForObject("SELECT id FROM members WHERE email = ?", Long.class, email);
    }
}

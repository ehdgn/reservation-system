package com.reservation.notice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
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
import com.reservation.reservation.ReservationService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mail.SimpleMailMessage;

// 손님 알림: 필요한 사람에게만, 한 번만, 메일 서버가 멈춰도 잊지 않고
class NoticeTest extends ApiTestSupport {

    static final LocalDate DAY = LocalDate.of(2027, 3, 8); // 월요일, 18:00 슬롯
    static final LocalDateTime BOOKED = LocalDateTime.of(2027, 3, 1, 12, 0);
    static final LocalDateTime DAY_BEFORE = DAY.minusDays(1).atTime(10, 0);

    @Autowired FakeMailSender mail;
    @Autowired NoticeService noticeService;
    @Autowired ReservationService reservationService;

    Cookie owner;
    Cookie customer;
    long customerId;
    long storeId;

    @BeforeEach
    void setUp() throws Exception {
        mail.reset();
        clock.setNow(LocalDateTime.of(2027, 2, 20, 12, 0));
        owner = signUpAndLogin("owner@test.com", Role.OWNER);
        customer = signUpAndLogin("customer@test.com", Role.CUSTOMER);
        customerId = memberId("customer@test.com");
        storeId = createStore(owner);
        createSlots(owner, storeId, DAY, DAY.plusDays(1)).andExpect(status().isCreated());
        clock.setNow(BOOKED);
    }

    @Test
    void store_cancel_mails_the_customer_once() throws Exception {
        long id = confirmed(customerId, DAY);

        cancel(owner, id);
        assertThat(mail.sent).as("취소 요청 안에서는 메일을 기다리지 않는다").isEmpty();
        noticeService.sendPending();
        noticeService.sendPending();

        SimpleMailMessage message = onlyMail();
        assertThat(message.getTo()).containsExactly("customer@test.com");
        assertThat(message.getSubject()).isEqualTo("테스트 식당 3월 8일 (월) 18:00 예약이 가게 사정으로 취소됐어요");
        assertThat(message.getText()).contains("예약금 10,000원은 모두 돌려드려요", "/reservations");
        assertThat(noticeStatus(id)).isEqualTo("SENT");
    }

    // 체험 계정. 알림함에는 그대로 보인다
    @Test
    void example_addresses_get_the_notice_but_no_mail() throws Exception {
        signUp("demo-guest-1@Example.com", Role.CUSTOMER);
        long guestId = memberId("demo-guest-1@example.com");
        long id = confirmed(guestId, DAY);
        cancel(owner, id);
        noticeService.sendPending();
        assertThat(mail.sent).isEmpty();
        assertThat(noticeStatus(id)).isEqualTo("SKIPPED");
        assertThat(noticeService.unread(guestId).count()).isEqualTo(1);
    }

    @Test
    void customer_cancel_sends_nothing() throws Exception {
        cancel(customer, confirmed(customerId, DAY));
        noticeService.sendPending();
        assertThat(mail.sent).isEmpty();
    }

    // 확정되지 않은 예약, 모레 예약, 오늘 예약한 손님에게는 보내지 않는다. 작업은 매시간 돌지만 메일은 한 번
    @Test
    void reminder_goes_once_to_confirmed_visits_of_tomorrow() throws Exception {
        long tomorrow = confirmed(customerId, DAY);
        confirmed(customerId, DAY.plusDays(1));
        reservationService.hold(customerId, slotId(storeId, DAY, 3), 2);
        signUp("today@test.com", Role.CUSTOMER);
        clock.setNow(DAY_BEFORE.minusHours(1));
        confirmed(memberId("today@test.com"), DAY);

        clock.setNow(DAY_BEFORE);
        noticeService.createVisitReminders();
        noticeService.sendPending();
        clock.setNow(DAY_BEFORE.plusHours(1));
        noticeService.createVisitReminders();
        noticeService.sendPending();

        assertThat(onlyMail().getSubject()).isEqualTo("테스트 식당 3월 8일 (월) 18:00 예약을 알려드려요");
        assertThat(jdbcTemplate.queryForList("SELECT reservation_id FROM notices", Long.class)).containsExactly(tomorrow);
    }

    @Test
    void reminder_is_skipped_if_canceled_before_sending() throws Exception {
        long id = confirmed(customerId, DAY);
        clock.setNow(DAY_BEFORE);
        noticeService.createVisitReminders();
        cancel(customer, id);

        noticeService.sendPending();

        assertThat(mail.sent).isEmpty();
        assertThat(noticeStatus(id)).isEqualTo("SKIPPED");
    }

    @Test
    void retries_after_mail_server_recovers() throws Exception {
        long id = confirmed(customerId, DAY);
        mail.down = true;
        cancel(owner, id);
        noticeService.sendPending();
        assertThat(noticeStatus(id)).isEqualTo("PENDING");

        mail.down = false;
        noticeService.sendPending();
        assertThat(mail.sent).as("바로 다시 보내지 않고 기다린다").isEmpty();
        clock.setNow(BOOKED.plusMinutes(NoticeService.FIRST_RETRY_MINUTES));
        noticeService.sendPending();

        onlyMail();
        assertThat(noticeStatus(id)).isEqualTo("SENT");
    }

    @Test
    void gives_up_after_max_attempts() throws Exception {
        long id = confirmed(customerId, DAY);
        mail.down = true;
        cancel(owner, id);
        for (int i = 0; i < NoticeService.MAX_ATTEMPTS; i++) {
            assertThat(noticeStatus(id)).isEqualTo("PENDING");
            clock.setNow(BOOKED.plusDays(1).plusHours(i * 3L)); // 가장 긴 대기(80분)보다 길게
            noticeService.sendPending();
        }
        assertThat(noticeStatus(id)).isEqualTo("FAILED");
    }

    // 서버 여러 대가 같은 순간에 알림을 만들고 보내도 메일은 한 통
    @Test
    void many_servers_send_one_mail() throws Exception {
        confirmed(customerId, DAY);
        clock.setNow(DAY_BEFORE);
        int servers = 8;
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(servers)) {
            for (int i = 0; i < servers; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    noticeService.createVisitReminders();
                    noticeService.sendPending();
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> result : results) result.get(30, TimeUnit.SECONDS);
        }
        onlyMail();
    }

    private SimpleMailMessage onlyMail() {
        assertThat(mail.sent).hasSize(1);
        return mail.sent.getFirst();
    }

    // 결제까지 끝난 18:00, 2명 예약
    private long confirmed(long memberId, LocalDate date) throws Exception {
        long id = reservationService.hold(memberId, slotId(storeId, date, 7), 2);
        jdbcTemplate.update("UPDATE reservations SET status = 'CONFIRMED' WHERE id = ?", id);
        return id;
    }

    private void cancel(Cookie who, long id) throws Exception {
        mockMvc.perform(patch("/api/v1/reservations/" + id).cookie(who).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"CANCELED\"}")).andExpect(status().isOk());
    }

    private long memberId(String email) {
        return jdbcTemplate.queryForObject("SELECT id FROM members WHERE email = ?", Long.class, email);
    }

    private String noticeStatus(long reservationId) {
        return jdbcTemplate.queryForObject("SELECT status FROM notices WHERE reservation_id = ?", String.class, reservationId);
    }
}

package com.reservation.payment;

import static org.hamcrest.Matchers.allOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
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
import java.util.concurrent.TimeoutException;

import com.reservation.ApiTestSupport;
import com.reservation.ReservationInvariants;
import com.reservation.global.error.BusinessException;
import com.reservation.member.Role;
import com.reservation.payment.FakePaymentClient.Failure;
import com.reservation.reservation.ReservationService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;

// 결제·환불·만료. 예약 상태와 함께 "손님이 실제로 낸 돈"(가짜 카카오페이의 장부)을 항상 확인한다
class PaymentApiTest extends ApiTestSupport {

    static final LocalDate DAY = LocalDate.of(2027, 3, 8);          // 18:00 슬롯
    static final LocalDateTime BOOKED = LocalDateTime.of(2027, 3, 1, 12, 0);
    static final LocalDateTime HOLD_EXPIRES = BOOKED.plusMinutes(10);
    static final int DEPOSIT = 10_000;                              // 5,000원 × 2명

    @Autowired FakePaymentClient kakao;
    @Autowired PaymentService paymentService;
    @Autowired PaymentRepository paymentRepository;
    @Autowired TransactionTemplate transactionTemplate;
    @Autowired ReservationService reservationService;

    Cookie owner;
    Cookie customer;
    long storeId;
    long slotId;
    long reservationId;

    @BeforeEach
    void setUp() throws Exception {
        kakao.reset();
        clock.setNow(LocalDateTime.of(2027, 2, 20, 12, 0));
        owner = signUpAndLogin("owner@test.com", Role.OWNER);
        storeId = createStore(owner);
        createSlots(owner, storeId, DAY, DAY).andExpect(status().isCreated());
        slotId = slotId(storeId, DAY, 7);
        customer = signUpAndLogin("customer@test.com", Role.CUSTOMER);

        clock.setNow(BOOKED);
        reservationId = book();
    }

    private long book() throws Exception {
        joinQueue(customer, storeId).andExpect(status().isCreated());
        return idOf(mockMvc.perform(post("/api/v1/reservations").cookie(customer).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"slotId":%d,"partySize":2}
                                """.formatted(slotId)))
                .andExpect(status().isCreated())
                .andReturn());
    }

    @Test
    void paying_confirms_the_reservation() throws Exception {
        String orderId = prepare();

        callback(orderId, "approve?pg_token=token");

        assertState("CONFIRMED", "APPROVED", DEPOSIT);
        assertNotices("CONFIRMED");
        mockMvc.perform(get("/payments/" + orderId)).andExpect(status().isOk())
                .andExpect(content().string(containsString("예약이 확정되었습니다")))
                .andExpect(content().string(containsString("10,000")))
                .andExpect(content().string(not(containsString("테스트 식당")))); // 로그인 없이 열리므로 어디를 예약했는지는 숨긴다
        mockMvc.perform(get("/payments/" + orderId).cookie(customer)).andExpect(content().string(containsString("테스트 식당")));
        mockMvc.perform(get("/payments/" + orderId).cookie(owner)).andExpect(status().isOk())
                .andExpect(content().string(not(containsString("테스트 식당"))));
    }

    @Test
    void only_the_customer_with_an_active_hold_can_start_paying() throws Exception {
        Cookie other = signUpAndLogin("other@test.com", Role.CUSTOMER);
        prepareRequest(other).andExpect(status().isForbidden());

        clock.setNow(HOLD_EXPIRES);
        prepareRequest(customer).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("INVALID_STATUS_TRANSITION"));
    }

    // 새로고침·중복 클릭으로 같은 콜백이 한꺼번에 와도 승인 요청은 한 번만
    @Test
    void duplicate_callbacks_approve_only_once() throws Exception {
        String orderId = prepare();

        runTogether(10, () -> paymentService.approve(orderId, "token"));

        assertThat(kakao.approveCalls).hasValue(1);
        assertState("CONFIRMED", "APPROVED", DEPOSIT);
    }

    // PLAN.md 4장의 핵심 경합: 승인을 기다리는 사이에 10분이 지나 예약이 만료됐다
    @Test
    void hold_expiring_during_approval_is_fully_refunded() throws Exception {
        String orderId = prepare();
        kakao.duringApprove = () -> {
            clock.setNow(HOLD_EXPIRES);
            reservationService.expireHolds();
        };

        callback(orderId, "approve?pg_token=token");
        assertState("EXPIRED", "REFUND_PENDING", DEPOSIT);

        assertNotices(); // 확정되지 않았으니 확정 알림이 가면 안 된다
        paymentService.finishPending();
        assertState("EXPIRED", "CANCELED", 0);
        assertNotices("REFUNDED");
    }

    // 확정이 커밋되기 전에 만료 시각이 지나면, 새 예약이 옛 HOLD를 "만료"로 읽고 같은 자리를 또 내줄 수 있다 (dev-team 점검에서 QA가 발견)
    @Test
    void booking_at_the_expiry_moment_never_takes_a_seat_being_confirmed() throws Exception {
        jdbcTemplate.update("UPDATE time_slots SET capacity = 2 WHERE id = ?", slotId); // 이 예약 하나로 꽉 찬 자리
        long rivalId = idOf(signUp("rival@test.com", Role.CUSTOMER));
        String orderId = prepare();
        jdbcTemplate.update("UPDATE payments SET status = 'APPROVING' WHERE order_id = ?", orderId);
        Payment payment = paymentRepository.findByOrderId(orderId).orElseThrow();
        clock.setNow(HOLD_EXPIRES.minusNanos(1_000_000));

        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<Long> rival = transactionTemplate.execute(tx -> {
                reservationService.confirmPaid(payment, BOOKED);
                clock.setNow(HOLD_EXPIRES); // 아직 커밋 전
                Future<Long> booking = pool.submit(() -> reservationService.hold(rivalId, slotId, 2));
                waitBriefly(booking);
                return booking;
            });
            assertThatThrownBy(() -> rival.get(30, TimeUnit.SECONDS)).hasRootCauseInstanceOf(BusinessException.class)
                    .hasMessageContaining("남은 자리=0"); // 마감으로 거절
        }

        assertState("CONFIRMED", "APPROVED", 0);
        ReservationInvariants.assertHold(jdbcTemplate, HOLD_EXPIRES);
    }

    // 반대 순서: 확정 쪽이 "만료 전"이라고 시각을 읽은 직후, 만료 시각에 온 새 예약이 먼저 자리를 가져갔다
    @Test
    void confirming_after_the_seat_was_given_away_is_refunded() throws Exception {
        jdbcTemplate.update("UPDATE time_slots SET capacity = 2 WHERE id = ?", slotId);
        long rivalId = idOf(signUp("rival@test.com", Role.CUSTOMER));
        String orderId = prepare();
        jdbcTemplate.update("UPDATE payments SET status = 'APPROVING' WHERE order_id = ?", orderId);
        Payment payment = paymentRepository.findByOrderId(orderId).orElseThrow();

        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<?> confirming = transactionTemplate.execute(tx -> {
                clock.setNow(HOLD_EXPIRES);
                reservationService.hold(rivalId, slotId, 2);
                clock.setNow(HOLD_EXPIRES.minusNanos(1_000_000)); // 확정 쪽이 조금 먼저 읽은 시각
                Future<?> confirm = pool.submit(() -> reservationService.confirmPaid(payment, BOOKED));
                waitBriefly(confirm);
                clock.setNow(HOLD_EXPIRES);
                return confirm;
            });
            confirming.get(30, TimeUnit.SECONDS);
        }

        ReservationInvariants.assertHold(jdbcTemplate, HOLD_EXPIRES);
        assertThat(paymentStatus(orderId)).as("자리를 못 받은 손님은 전액 환불").isEqualTo("REFUND_PENDING");
    }

    @Test
    void canceling_during_approval_is_fully_refunded() throws Exception {
        String orderId = prepare();
        kakao.duringApprove = this::cancelReservation;

        callback(orderId, "approve?pg_token=token");
        paymentService.finishPending();

        assertState("CANCELED", "CANCELED", 0);
    }

    // 결제 창을 두 개 열어 둘 다 결제하면 하나만 받고 하나는 돌려준다
    @Test
    void paying_twice_for_one_reservation_refunds_one() throws Exception {
        String first = prepare();
        String second = prepare();
        kakao.duringApprove = () -> paymentService.approve(second, "token");

        callback(first, "approve?pg_token=token");
        paymentService.finishPending();

        assertThat(kakao.approveCalls).hasValue(2);
        assertThat(paymentStatus(first)).isEqualTo("CANCELED");
        assertThat(paymentStatus(second)).isEqualTo("APPROVED");
        assertThat(reservationStatus()).isEqualTo("CONFIRMED");
        assertThat(kakao.netPaid()).isEqualTo(DEPOSIT);
    }

    @Test
    void callback_after_expiry_never_charges() throws Exception {
        String orderId = prepare();
        clock.setNow(HOLD_EXPIRES);

        callback(orderId, "approve?pg_token=token");

        assertThat(kakao.approveCalls).hasValue(0);
        assertThat(paymentStatus(orderId)).isEqualTo("FAILED");
    }

    @Test
    void rejected_or_abandoned_payment_can_be_retried() throws Exception {
        kakao.approveFailure = Failure.REJECTED;
        callback(prepare(), "approve?pg_token=token");
        assertState("HOLD", "FAILED", 0);

        callback(prepare(), "cancel");
        assertState("HOLD", "FAILED", 0);

        kakao.approveFailure = Failure.NONE;
        callback(prepare(), "approve?pg_token=token");
        assertState("CONFIRMED", "APPROVED", DEPOSIT);
    }

    // 돈은 나갔는데 응답을 못 받았다. 실패로 처리하면 돈만 받고 예약은 없는 상태가 된다
    @Test
    void approval_timeout_after_payment_is_recovered() throws Exception {
        kakao.approveFailure = Failure.TIMEOUT_AFTER;
        callback(prepare(), "approve?pg_token=token");
        assertState("HOLD", "APPROVING", DEPOSIT);

        paymentService.finishPending(); // 아직 2분이 안 지나 건드리지 않는다
        assertState("HOLD", "APPROVING", DEPOSIT);

        clock.setNow(BOOKED.plus(PaymentService.STALE_AFTER));
        paymentService.finishPending();
        assertState("CONFIRMED", "APPROVED", DEPOSIT);
    }

    // 승인 응답도, 그 뒤의 조회도 답이 없으면 영원히 물어보며 손님은 탈퇴도 못 했다. 하루가 지나면 운영자에게 보인다
    @ParameterizedTest
    @EnumSource(names = {"TIMEOUT_AFTER", "TIMEOUT_BEFORE"})
    void approval_nobody_can_check_is_handed_to_the_admin(Failure approval) throws Exception {
        boolean charged = approval == Failure.TIMEOUT_AFTER;
        int paid = charged ? DEPOSIT : 0;
        kakao.approveFailure = approval;
        callback(prepare(), "approve?pg_token=token");
        kakao.orderFailure = Failure.REJECTED;
        clock.setNow(HOLD_EXPIRES);
        reservationService.expireHolds();

        clock.setNow(BOOKED.plus(PaymentService.APPROVAL_GIVE_UP).minusSeconds(1));
        paymentService.finishPending();
        assertState("EXPIRED", "APPROVING", paid);
        clock.setNow(LocalDateTime.now(clock).plus(PaymentService.STALE_AFTER));
        paymentService.finishPending();
        assertState("EXPIRED", "REFUND_FAILED", paid);

        Cookie admin = admin();
        mockMvc.perform(get("/admin/refunds").cookie(admin)).andExpect(content().string(allOf(
                containsString("결제됐는지 확인하지 못함"), containsString("10,000원"))));
        kakao.orderFailure = Failure.NONE;
        refundDesk(admin, lastPaymentId(), "retry", null).andExpect(status().isNoContent());
        paymentService.finishPending();

        assertState("EXPIRED", charged ? "CANCELED" : "FAILED", 0);
        assertThat(kakao.cancelCalls).hasValue(charged ? 1 : 0);
        if (charged) assertNotices("REFUNDED");
        else assertNotices(); // 받은 적 없는 돈을 돌려줬다고 알리지 않는다
    }

    @Test
    void approval_timeout_before_payment_becomes_failed() throws Exception {
        kakao.approveFailure = Failure.TIMEOUT_BEFORE;
        callback(prepare(), "approve?pg_token=token");

        clock.setNow(BOOKED.plus(PaymentService.STALE_AFTER));
        paymentService.finishPending();

        assertState("HOLD", "FAILED", 0);
    }

    @Test
    void canceling_24_hours_before_refunds_everything() throws Exception {
        callback(prepare(), "approve?pg_token=token");
        clock.setNow(DAY.minusDays(1).atTime(18, 0)); // 정확히 24시간 전

        cancelReservation();
        paymentService.finishPending();

        assertState("CANCELED", "CANCELED", 0);
    }

    @Test
    void canceling_later_than_24_hours_before_refunds_half() throws Exception {
        callback(prepare(), "approve?pg_token=token");
        clock.setNow(DAY.minusDays(1).atTime(18, 0, 1));

        cancelReservation();
        paymentService.finishPending();

        assertState("CANCELED", "PARTIAL_CANCELED", DEPOSIT / 2);
        assertMyReservationsShow("직접 취소함", "5,000원 환불 완료");
        assertNotices("CONFIRMED", "REFUNDED");
        mockMvc.perform(get("/api/v1/notices").cookie(customer))
                .andExpect(jsonPath("$.content[0].message").value("5,000원을 결제하신 카카오페이로 돌려드렸어요."));
    }

    // 가게 사정이면 당일이라도 손님이 손해 보지 않는다
    @Test
    void cancellation_by_the_store_always_refunds_everything() throws Exception {
        callback(prepare(), "approve?pg_token=token");
        clock.setNow(DAY.atTime(17, 0));

        changeStatus(owner, "CANCELED");
        // 알림을 놓쳤어도 손님이 이 화면에서 누가 취소했고 얼마를 돌려받는지 알 수 있어야 한다
        assertMyReservationsShow("가게가 취소함", "10,000원 환불 중");
        paymentService.finishPending();

        assertState("CANCELED", "CANCELED", 0);
        assertMyReservationsShow("가게가 취소함", "10,000원 환불 완료");
    }

    @Test
    void no_show_is_never_refunded() throws Exception {
        callback(prepare(), "approve?pg_token=token");
        clock.setNow(DAY.atTime(18, 0));

        changeStatus(owner, "NO_SHOW");
        paymentService.finishPending();

        assertState("NO_SHOW", "APPROVED", DEPOSIT);
    }

    // 17:55에 잡은 18:00 자리는 18:05가 아니라 18:00까지만 결제할 수 있다
    @Test
    void seat_booked_just_before_the_start_cannot_be_paid_after_it() throws Exception {
        clock.setNow(DAY.atTime(17, 55));
        reservationId = book();
        String orderId = prepare();

        clock.setNow(DAY.atTime(18, 0));
        callback(orderId, "approve?pg_token=token");

        assertThat(kakao.approveCalls).hasValue(0);
        assertThat(paymentStatus(orderId)).isEqualTo("FAILED");
    }

    // 50% 환불이 됐는데 응답만 못 받았다. 확인 없이 다시 보내면 전액이 환불된다
    @Test
    void refund_timeout_does_not_refund_twice() throws Exception {
        callback(prepare(), "approve?pg_token=token");
        clock.setNow(DAY.atTime(10, 0));
        cancelReservation();
        kakao.cancelFailure = Failure.TIMEOUT_AFTER;
        paymentService.finishPending();
        assertState("CANCELED", "REFUNDING", DEPOSIT / 2);

        kakao.cancelFailure = Failure.NONE;
        clock.setNow(DAY.atTime(10, 0).plus(PaymentService.STALE_AFTER));
        paymentService.finishPending();

        assertState("CANCELED", "PARTIAL_CANCELED", DEPOSIT / 2);
        assertThat(kakao.cancelCalls).hasValue(1);
        assertNotices("CONFIRMED", "REFUNDED"); // 환불이 끝난 뒤에 한 번만
    }

    @Test
    void refund_that_keeps_failing_waits_longer_and_finally_stops() throws Exception {
        callback(prepare(), "approve?pg_token=token");
        changeStatus(owner, "CANCELED");
        kakao.cancelFailure = Failure.REJECTED;

        LocalDateTime at = BOOKED;
        for (int i = 0; i < PaymentService.MAX_REFUND_ATTEMPTS; i++) {
            clock.setNow(at);
            paymentService.finishPending();
            assertThat(kakao.cancelCalls).hasValue(i + 1);
            at = at.plus(PaymentService.STALE_AFTER.multipliedBy(1L << i));
            clock.setNow(at.minusSeconds(1));
            paymentService.finishPending();
            assertThat(kakao.cancelCalls).as("기다리는 동안에는 보내지 않는다").hasValue(i + 1);
        }

        assertState("CANCELED", "REFUND_FAILED", DEPOSIT);
        assertMyReservationsShow("환불 지연");
        clock.setNow(at.plusDays(1));
        paymentService.finishPending();
        assertThat(kakao.cancelCalls).as("멈춘 뒤에는 다시 보내지 않는다").hasValue(PaymentService.MAX_REFUND_ATTEMPTS);
    }

    @Test
    void admin_sees_why_a_refund_stopped_and_retries_it() throws Exception {
        long paymentId = stopRefund();
        Cookie admin = admin();
        mockMvc.perform(get("/admin/refunds").cookie(admin)).andExpect(status().isOk())
                .andExpect(content().string(containsString("멈춤, 확인 필요")))
                .andExpect(content().string(containsString("<dd>거절</dd>")))
                .andExpect(content().string(containsString("테스트 식당, 3월 8일 (월) 18:00")));

        kakao.cancelFailure = Failure.NONE;
        refundDesk(admin, paymentId, "retry", null).andExpect(status().isNoContent());
        refundDesk(admin, paymentId, "retry", null).andExpect(status().isConflict()); // 두 번 눌러도 한 번만
        mockMvc.perform(get("/admin/refunds").cookie(admin)).andExpect(content().string(containsString("자동으로 다시 시도 중")));
        paymentService.finishPending();

        assertState("CANCELED", "CANCELED", 0);
        mockMvc.perform(get("/admin/refunds").cookie(admin)).andExpect(content().string(containsString("실패한 환불이 없습니다")));
    }

    // 돈은 돌려줬는데 응답만 못 받아 멈춘 경우. 다시 눌러도 두 번 돌려주지 않는다
    @Test
    void retrying_a_refund_that_had_gone_through_does_not_pay_twice() throws Exception {
        callback(prepare(), "approve?pg_token=token");
        clock.setNow(DAY.atTime(10, 0));
        cancelReservation(); // 50% 환불
        kakao.cancelFailure = Failure.TIMEOUT_AFTER;
        paymentService.finishPending();
        jdbcTemplate.update("UPDATE payments SET status = 'REFUND_FAILED'");

        kakao.cancelFailure = Failure.NONE;
        refundDesk(admin(), lastPaymentId(), "retry", null).andExpect(status().isNoContent());
        paymentService.finishPending();

        assertState("CANCELED", "PARTIAL_CANCELED", DEPOSIT / 2);
        assertThat(kakao.cancelCalls).hasValue(1);
    }

    @Test
    void admin_records_a_refund_made_outside_kakaopay() throws Exception {
        long paymentId = stopRefund();
        Cookie admin = admin();
        int calls = kakao.cancelCalls.get();
        refundDesk(admin, paymentId, "manual-completion", "{\"note\":\" \"}").andExpect(status().isBadRequest());

        refundDesk(admin, paymentId, "manual-completion", "{\"note\":\"계좌 이체\"}").andExpect(status().isNoContent());
        refundDesk(admin, paymentId, "manual-completion", "{\"note\":\"또\"}").andExpect(status().isConflict());
        clock.setNow(LocalDateTime.now(clock).plusDays(2));
        paymentService.finishPending();

        assertThat(kakao.cancelCalls).as("카카오페이로는 보내지 않는다").hasValue(calls);
        assertThat(jdbcTemplate.queryForMap("""
                SELECT p.status, p.canceled_amount, p.refund_note, m.email FROM payments p JOIN members m ON m.id = p.refund_handled_by
                """).values()).containsExactly("CANCELED", DEPOSIT, "계좌 이체", "admin@test.com");
        assertNotices("CONFIRMED", "STORE_CANCELED", "REFUNDED");
        assertMyReservationsShow("환불 완료");
    }

    @Test
    void only_admins_can_touch_refunds_and_nobody_can_sign_up_as_admin() throws Exception {
        long paymentId = stopRefund();
        for (Cookie who : List.of(owner, customer)) {
            mockMvc.perform(get("/admin/refunds").cookie(who)).andExpect(status().isForbidden());
            refundDesk(who, paymentId, "retry", null).andExpect(status().isForbidden());
            refundDesk(who, paymentId, "manual-completion", "{\"note\":\"x\"}").andExpect(status().isForbidden());
        }
        mockMvc.perform(get("/admin/refunds")).andExpect(redirectedUrl("/login?next=%2Fadmin%2Frefunds"));
        mockMvc.perform(post("/api/v1/members").with(csrf()).contentType(MediaType.APPLICATION_JSON).content("""
                        {"email":"evil@test.com","password":"password123","name":"나","phone":"010-1234-5678","role":"ADMIN"}
                        """)).andExpect(status().isBadRequest());
        refundDesk(admin(), 999_999, "retry", null).andExpect(status().isNotFound());
        assertState("CANCELED", "REFUND_FAILED", DEPOSIT);
    }

    // 가게가 취소했는데 카카오페이가 계속 거절해 멈춘 환불
    private long stopRefund() throws Exception {
        callback(prepare(), "approve?pg_token=token");
        changeStatus(owner, "CANCELED");
        kakao.cancelFailure = Failure.REJECTED;
        for (int i = 0; i < PaymentService.MAX_REFUND_ATTEMPTS; i++) {
            paymentService.finishPending();
            clock.setNow(LocalDateTime.now(clock).plusDays(1));
        }
        return lastPaymentId();
    }

    private long lastPaymentId() {
        return jdbcTemplate.queryForObject("SELECT MAX(id) FROM payments", Long.class);
    }

    // 운영자는 가입할 수 없고 DB에서 바꾼다. 역할은 로그인할 때 세션에 담긴다
    private Cookie admin() throws Exception {
        signUp("admin@test.com", Role.CUSTOMER);
        jdbcTemplate.update("UPDATE members SET role = 'ADMIN' WHERE email = 'admin@test.com'");
        return login("admin@test.com", PASSWORD);
    }

    private ResultActions refundDesk(Cookie who, long paymentId, String action, String body) throws Exception {
        var request = post("/api/v1/admin/refunds/" + paymentId + "/" + action).cookie(who).with(csrf());
        if (body != null) request.contentType(MediaType.APPLICATION_JSON).content(body);
        return mockMvc.perform(request);
    }

    // 서버 여러 대의 뒤처리 작업이 같은 순간에 돌아도 환불은 한 번
    @Test
    void concurrent_workers_refund_only_once() throws Exception {
        callback(prepare(), "approve?pg_token=token");
        clock.setNow(DAY.atTime(10, 0));
        cancelReservation();

        runTogether(8, paymentService::finishPending);

        assertThat(kakao.cancelCalls).hasValue(1);
        assertState("CANCELED", "PARTIAL_CANCELED", DEPOSIT / 2);
    }

    @Test
    void unpaid_hold_expires_exactly_at_ten_minutes() {
        clock.setNow(HOLD_EXPIRES.minusSeconds(1));
        reservationService.expireHolds();
        assertThat(reservationStatus()).isEqualTo("HOLD");

        clock.setNow(HOLD_EXPIRES);
        reservationService.expireHolds();
        assertThat(reservationStatus()).isEqualTo("EXPIRED");
    }

    @Test
    void confirmed_reservation_never_expires() throws Exception {
        callback(prepare(), "approve?pg_token=token");

        clock.setNow(HOLD_EXPIRES.plusHours(1));
        reservationService.expireHolds();

        assertState("CONFIRMED", "APPROVED", DEPOSIT);
    }

    private String prepare() throws Exception {
        String body = prepareRequest(customer).andExpect(status().isCreated())
                .andExpect(jsonPath("$.redirectPcUrl").value("https://pay.test/pc"))
                .andReturn().getResponse().getContentAsString();
        return jsonMapper.readTree(body).get("orderId").asString();
    }

    private ResultActions prepareRequest(Cookie who) throws Exception {
        return mockMvc.perform(post("/api/v1/reservations/" + reservationId + "/payment").cookie(who).with(csrf()));
    }

    // 카카오페이가 돌려보낸 브라우저. 로그인 쿠키가 없어도 처리돼야 한다
    private void callback(String orderId, String action) throws Exception {
        mockMvc.perform(get("/payments/kakao/" + orderId + "/" + action))
                .andExpect(redirectedUrl("/payments/" + orderId));
    }

    private void cancelReservation() {
        changeStatus(customer, "CANCELED");
    }

    private void assertMyReservationsShow(String... texts) throws Exception {
        for (String text : texts) {
            mockMvc.perform(get("/reservations").cookie(customer)).andExpect(status().isOk())
                    .andExpect(content().string(containsString(text)));
        }
    }

    private void assertNotices(String... types) {
        assertThat(jdbcTemplate.queryForList("SELECT type FROM notices ORDER BY id", String.class)).containsExactly(types);
    }

    private void changeStatus(Cookie who, String target) {
        try {
            mockMvc.perform(patch("/api/v1/reservations/" + reservationId).cookie(who).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON).content("""
                                    {"status":"%s"}
                                    """.formatted(target)))
                    .andExpect(status().isOk());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private void waitBriefly(Future<?> future) {
        try {
            future.get(1, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            // 락을 기다리는 중 (정상)
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private void runTogether(int threads, Runnable action) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                start.await();
                action.run();
                return null;
            }));
        }
        start.countDown();
        for (Future<?> future : futures) future.get(30, TimeUnit.SECONDS); // 예외가 있었으면 여기서 실패
        pool.shutdown();
    }

    // 가장 최근 결제 시도의 상태와, 손님이 실제로 낸 돈
    private void assertState(String reservation, String payment, int netPaid) {
        assertThat(reservationStatus()).isEqualTo(reservation);
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM payments ORDER BY id DESC LIMIT 1", String.class)).isEqualTo(payment);
        assertThat(kakao.netPaid()).as("손님이 실제로 낸 돈").isEqualTo(netPaid);
    }

    private String reservationStatus() {
        return jdbcTemplate.queryForObject("SELECT status FROM reservations WHERE id = ?", String.class, reservationId);
    }

    private String paymentStatus(String orderId) {
        return jdbcTemplate.queryForObject("SELECT status FROM payments WHERE order_id = ?", String.class, orderId);
    }
}

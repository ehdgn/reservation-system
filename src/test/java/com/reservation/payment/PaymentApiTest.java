package com.reservation.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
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

import com.reservation.ApiTestSupport;
import com.reservation.member.Role;
import com.reservation.payment.FakePaymentClient.Failure;
import com.reservation.reservation.ReservationService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

// 결제·환불·만료. 예약 상태와 함께 "손님이 실제로 낸 돈"(가짜 카카오페이의 장부)을 항상 확인한다
class PaymentApiTest extends ApiTestSupport {

    static final LocalDate DAY = LocalDate.of(2027, 3, 8);          // 18:00 슬롯
    static final LocalDateTime BOOKED = LocalDateTime.of(2027, 3, 1, 12, 0);
    static final LocalDateTime HOLD_EXPIRES = BOOKED.plusMinutes(10);
    static final int DEPOSIT = 10_000;                              // 5,000원 × 2명

    @Autowired FakePaymentClient kakao;
    @Autowired PaymentService paymentService;
    @Autowired ReservationService reservationService;

    Cookie customer;
    long reservationId;

    @BeforeEach
    void setUp() throws Exception {
        kakao.reset();
        clock.setNow(LocalDateTime.of(2027, 2, 20, 12, 0));
        Cookie owner = signUpAndLogin("owner@test.com", Role.OWNER);
        long storeId = createStore(owner);
        createSlots(owner, storeId, DAY, DAY).andExpect(status().isCreated());
        long slotId = slotId(storeId, DAY, 7);
        customer = signUpAndLogin("customer@test.com", Role.CUSTOMER);

        clock.setNow(BOOKED);
        joinQueue(customer, storeId).andExpect(status().isCreated());
        reservationId = idOf(mockMvc.perform(post("/api/v1/reservations").cookie(customer).with(csrf())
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
        mockMvc.perform(get("/payments/" + orderId)).andExpect(status().isOk())
                .andExpect(content().string(containsString("예약이 확정되었습니다")))
                .andExpect(content().string(containsString("10,000")));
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

        paymentService.finishPending();
        assertState("EXPIRED", "CANCELED", 0);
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
        try {
            mockMvc.perform(patch("/api/v1/reservations/" + reservationId).cookie(customer).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON).content("""
                                    {"status":"CANCELED"}
                                    """))
                    .andExpect(status().isOk());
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

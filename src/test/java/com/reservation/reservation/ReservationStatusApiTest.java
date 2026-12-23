package com.reservation.reservation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import com.reservation.ApiTestSupport;
import com.reservation.global.error.BusinessException;
import com.reservation.global.error.ErrorCode;
import com.reservation.member.Role;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

// PLAN.md 4장 "예약 상태 전이표"의 칸을 하나씩 확인한다. 표가 바뀌면 이 테스트부터 바뀌어야 한다
class ReservationStatusApiTest extends ApiTestSupport {

    static final LocalDate DAY = LocalDate.of(2027, 3, 8);
    static final LocalDateTime BEFORE_START = DAY.atTime(17, 0); // 18:00 슬롯 시작 전
    static final LocalDateTime AFTER_START = DAY.atTime(18, 30); // 18:00 슬롯 시작 후

    @Autowired ReservationService reservationService;

    Map<String, Cookie> actors;
    long reservationId;

    @BeforeEach
    void setUp() throws Exception {
        clock.setNow(LocalDateTime.of(2027, 2, 20, 12, 0));
        Cookie owner = signUpAndLogin("owner@test.com", Role.OWNER);
        long storeId = createStore(owner);
        createSlots(owner, storeId, DAY, DAY).andExpect(status().isCreated());
        long slotId = slotId(storeId, DAY, 7);
        Cookie customer = signUpAndLogin("customer@test.com", Role.CUSTOMER);
        actors = Map.of(
                "CUSTOMER", customer,
                "OWNER", owner,
                "OTHER_CUSTOMER", signUpAndLogin("other@test.com", Role.CUSTOMER),
                "OTHER_OWNER", signUpAndLogin("other-owner@test.com", Role.OWNER));

        clock.setNow(LocalDateTime.of(2027, 3, 1, 12, 0));
        joinQueue(customer, storeId).andExpect(status().isCreated());
        reservationId = idOf(mockMvc.perform(post("/api/v1/reservations").cookie(customer).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"slotId":%d,"partySize":2}
                                """.formatted(slotId)))
                .andExpect(status().isCreated())
                .andReturn());
    }

    @ParameterizedTest(name = "[{index}] {0} @{1} : {2} → {3} = {4} {5}")
    @CsvSource({
            // 시작 상태,     시점,         누가,            바꿀 상태,  HTTP, 에러 코드
            "HOLD,          BEFORE_START, CUSTOMER,       CANCELED,  200, ",
            "HOLD_EXPIRED,  BEFORE_START, CUSTOMER,       CANCELED,  409, INVALID_STATUS_TRANSITION",
            "CONFIRMED,     BEFORE_START, CUSTOMER,       CANCELED,  200, ",
            "CONFIRMED,     AFTER_START,  CUSTOMER,       CANCELED,  409, INVALID_STATUS_TRANSITION",
            "CONFIRMED,     AFTER_START,  OWNER,          VISITED,   200, ",
            "CONFIRMED,     BEFORE_START, OWNER,          VISITED,   409, INVALID_STATUS_TRANSITION",
            "CONFIRMED,     AFTER_START,  OWNER,          NO_SHOW,   200, ",
            "CONFIRMED,     BEFORE_START, OWNER,          NO_SHOW,   409, INVALID_STATUS_TRANSITION",
            "HOLD,          AFTER_START,  OWNER,          NO_SHOW,   409, INVALID_STATUS_TRANSITION",
            "CANCELED,      BEFORE_START, CUSTOMER,       CANCELED,  409, INVALID_STATUS_TRANSITION",
            "VISITED,       AFTER_START,  OWNER,          NO_SHOW,   409, INVALID_STATUS_TRANSITION",
            "NO_SHOW,       AFTER_START,  OWNER,          VISITED,   200, ",
            "NO_SHOW,       AFTER_START,  CUSTOMER,       VISITED,   403, FORBIDDEN",
            "NO_SHOW,       AFTER_START,  OTHER_OWNER,    VISITED,   403, FORBIDDEN",
            "NO_SHOW,       AFTER_START,  OWNER,          CANCELED,  409, INVALID_STATUS_TRANSITION",
            "CONFIRMED,     AFTER_START,  CUSTOMER,       VISITED,   403, FORBIDDEN",
            "CONFIRMED,     BEFORE_START, OWNER,          CANCELED,  200, ",
            "CONFIRMED,     AFTER_START,  OWNER,          CANCELED,  409, INVALID_STATUS_TRANSITION",
            "HOLD,          BEFORE_START, OWNER,          CANCELED,  409, INVALID_STATUS_TRANSITION",
            "CONFIRMED,     BEFORE_START, OTHER_OWNER,    CANCELED,  403, FORBIDDEN",
            "CONFIRMED,     BEFORE_START, OTHER_CUSTOMER, CANCELED,  403, FORBIDDEN",
            "CONFIRMED,     AFTER_START,  OTHER_OWNER,    NO_SHOW,   403, FORBIDDEN",
            "HOLD,          BEFORE_START, CUSTOMER,       CONFIRMED, 400, INVALID_INPUT",
    })
    void transition_table(String initial, String when, String actor, String target, int httpStatus, String errorCode) throws Exception {
        LocalDateTime actionTime = "BEFORE_START".equals(when) ? BEFORE_START : AFTER_START;
        putInState(initial, actionTime);
        clock.setNow(actionTime);

        ResultActions result = changeStatus(actors.get(actor), target).andExpect(status().is(httpStatus));

        String expectedInDb = httpStatus == 200 ? target : ("HOLD_EXPIRED".equals(initial) ? "HOLD" : initial);
        if (httpStatus == 200) {
            result.andExpect(jsonPath("$.status").value(target));
        } else {
            result.andExpect(jsonPath("$.error.code").value(errorCode));
        }
        assertThat(statusInDb()).as("거절되면 DB 상태는 그대로").isEqualTo(expectedInDb);
    }

    // 사장님이 "방문"과 "노쇼"를 거의 동시에 누른 경우: 먼저 바꾼 하나만 성공해야 한다 (조건부 UPDATE)
    @Test
    void concurrent_status_changes_let_only_one_win() throws Exception {
        putInState("CONFIRMED", AFTER_START);
        clock.setNow(AFTER_START);
        long ownerId = jdbcTemplate.queryForObject("SELECT id FROM members WHERE email = 'owner@test.com'", Long.class);

        int threads = 10;
        AtomicInteger success = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();
        Queue<Throwable> unexpected = new ConcurrentLinkedQueue<>();
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        for (int i = 0; i < threads; i++) {
            ReservationStatus target = i % 2 == 0 ? ReservationStatus.VISITED : ReservationStatus.NO_SHOW;
            pool.submit(() -> {
                try {
                    start.await();
                    reservationService.changeStatus(ownerId, reservationId, target);
                    success.incrementAndGet();
                } catch (BusinessException e) {
                    if (e.getErrorCode() == ErrorCode.INVALID_STATUS_TRANSITION) rejected.incrementAndGet();
                    else unexpected.add(e);
                } catch (Throwable e) {
                    unexpected.add(e);
                } finally {
                    done.countDown();
                }
            });
        }
        start.countDown();
        assertThat(done.await(30, TimeUnit.SECONDS)).isTrue();
        pool.shutdown();

        assertThat(unexpected).isEmpty();
        assertThat(success.get()).as("하나만 성공").isEqualTo(1);
        assertThat(rejected.get()).isEqualTo(threads - 1);
        assertThat(statusInDb()).isIn("VISITED", "NO_SHOW");
    }

    // 전이표만 검사하려고 결제를 거치지 않고 DB를 직접 바꿔 시작 상태를 만든다 (결제 흐름은 PaymentApiTest)
    private void putInState(String initial, LocalDateTime actionTime) {
        switch (initial) {
            case "HOLD" -> setRow("HOLD", actionTime.plusMinutes(5));
            case "HOLD_EXPIRED" -> setRow("HOLD", actionTime.minusMinutes(1));
            default -> setRow(initial, actionTime.minusDays(1));
        }
    }

    private void setRow(String status, LocalDateTime holdExpiresAt) {
        jdbcTemplate.update("UPDATE reservations SET status = ?, hold_expires_at = ? WHERE id = ?", status, holdExpiresAt, reservationId);
    }

    private String statusInDb() {
        return jdbcTemplate.queryForObject("SELECT status FROM reservations WHERE id = ?", String.class, reservationId);
    }

    private ResultActions changeStatus(Cookie who, String target) throws Exception {
        return mockMvc.perform(patch("/api/v1/reservations/" + reservationId).cookie(who).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"status":"%s"}
                        """.formatted(target)));
    }
}

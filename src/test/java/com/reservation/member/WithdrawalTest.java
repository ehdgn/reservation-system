package com.reservation.member;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import com.reservation.ApiTestSupport;
import com.reservation.global.error.BusinessException;
import com.reservation.global.error.ErrorCode;
import com.reservation.reservation.ReservationService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;

class WithdrawalTest extends ApiTestSupport {

    private static final LocalDate DAY = LocalDate.of(2027, 3, 8);
    private static final LocalDateTime NOW = LocalDateTime.of(2027, 3, 1, 12, 0);

    @Autowired ReservationService reservationService;
    @Autowired WithdrawalService withdrawalService;
    @Autowired TransactionTemplate transactionTemplate;

    private Cookie owner;
    private Cookie customer;
    private long customerId;
    private long storeId;
    private long slotId;

    @BeforeEach
    void setUp() throws Exception {
        clock.setNow(NOW);
        owner = signUpAndLogin("owner@test.com", Role.OWNER);
        storeId = createStore(owner);
        createSlots(owner, storeId, DAY, DAY).andExpect(status().isCreated());
        slotId = slotId(storeId, DAY, 7);
        customer = signUpAndLogin("customer@test.com", Role.CUSTOMER);
        customerId = memberId("customer@test.com");
    }

    @Test
    void personal_data_is_gone_but_past_reservations_stay() throws Exception {
        long reservationId = book("VISITED");
        jdbcTemplate.update("INSERT INTO notices (reservation_id, member_id, type, status, attempts, next_attempt_at, created_at, updated_at)"
                + " VALUES (?, ?, 'CONFIRMED', 'PENDING', 0, ?, ?, ?)", reservationId, customerId, NOW, NOW, NOW);
        jdbcTemplate.update("INSERT INTO vacancy_watches (time_slot_id, member_id, party_size, created_at, updated_at) VALUES (?, ?, 2, ?, ?)", slotId, customerId, NOW, NOW);
        Cookie otherDevice = login("customer@test.com", PASSWORD);

        withdraw(customer, "wrong-password").andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("PASSWORD_MISMATCH"));
        withdraw(customer, PASSWORD).andExpect(status().isNoContent());

        for (Cookie session : new Cookie[]{customer, otherDevice}) {
            mockMvc.perform(get("/api/v1/members/me").cookie(session)).andExpect(status().isUnauthorized());
            mockMvc.perform(get("/login").cookie(session)).andExpect(status().isOk());
        }
        Map<String, Object> member = jdbcTemplate.queryForMap("SELECT * FROM members WHERE id = ?", customerId);
        assertThat(member.values().toString()).doesNotContain("customer@test.com", "테스트", "010-1234-5678");
        assertThat(count("notices") + count("vacancy_watches")).isZero();
        mockMvc.perform(get("/owner/stores/" + storeId).param("date", DAY.toString()).cookie(owner))
                .andExpect(content().string(containsString("탈퇴한 회원")));

        signUpAndLogin("customer@test.com", Role.CUSTOMER); // 같은 이메일로 다시 가입할 수 있다
        assertThat(memberId("customer@test.com")).isNotEqualTo(customerId);
    }

    @Test
    void a_promise_or_money_in_progress_blocks_it() throws Exception {
        long reservationId = book("HOLD");
        blocked(customer, "UPCOMING_RESERVATION_EXISTS");
        setStatus(reservationId, "CONFIRMED");
        blocked(customer, "UPCOMING_RESERVATION_EXISTS");
        blocked(owner, "UPCOMING_RESERVATION_EXISTS");

        setStatus(reservationId, "CANCELED");
        jdbcTemplate.update("INSERT INTO payments (reservation_id, tid, order_id, amount, refund_amount, refund_attempts, status, created_at, updated_at)"
                + " VALUES (?, 'tid-1', 'order-1', 10000, 10000, 10, 'REFUND_FAILED', ?, ?)", reservationId, NOW, NOW);
        blocked(customer, "REFUND_IN_PROGRESS");
        jdbcTemplate.update("UPDATE payments SET status = 'CANCELED'");
        withdraw(customer, PASSWORD).andExpect(status().isNoContent());
    }

    @Test
    void an_owners_store_stops_taking_reservations() throws Exception {
        String link = "/stores/" + storeId;
        mockMvc.perform(get("/")).andExpect(content().string(containsString(link))); // 인기 순위가 캐시된다

        withdraw(owner, PASSWORD).andExpect(status().isNoContent());

        mockMvc.perform(get("/")).andExpect(status().isOk()).andExpect(content().string(not(containsString(link))));
        mockMvc.perform(get("/stores")).andExpect(content().string(not(containsString(link))));
        mockMvc.perform(get(link).param("date", DAY.toString())).andExpect(status().isOk())
                .andExpect(content().string(containsString("더 이상 예약을 받지 않는 가게입니다")));
        joinQueue(customer, storeId);
        mockMvc.perform(post("/api/v1/reservations").cookie(customer).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"slotId\":%d,\"partySize\":2}".formatted(slotId))).andExpect(jsonPath("$.error.code").value("STORE_CLOSED"));
    }

    // 손님의 예약이 아직 커밋되지 않은 순간에 사장님이 탈퇴한다. 기다리지 않고 "예약 없음"으로 보면 아무도 맞이하지 않는 예약이 생긴다
    @Test
    void withdrawing_waits_for_a_reservation_being_made() throws Exception {
        long ownerId = memberId("owner@test.com");
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<?> leaving = transactionTemplate.execute(tx -> {
                reservationService.hold(customerId, slotId, 2);
                Future<?> started = pool.submit(() -> withdrawalService.withdraw(ownerId, PASSWORD));
                assertThatThrownBy(() -> started.get(2, TimeUnit.SECONDS)).as("예약이 끝나기를 기다린다").isInstanceOf(TimeoutException.class);
                return started;
            });
            assertThatThrownBy(leaving::get).cause().isInstanceOfSatisfying(BusinessException.class,
                    e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.UPCOMING_RESERVATION_EXISTS));
        }
    }

    @Test
    void account_page_and_who_can_withdraw() throws Exception {
        mockMvc.perform(get("/account").cookie(customer)).andExpect(content().string(allOf(containsString("withdraw-form"),
                containsString("010-1234-5678"), containsString("바꿀 수 없습니다"))));
        mockMvc.perform(get("/account").cookie(owner)).andExpect(content().string(containsString("가게가 목록에서 사라지고")));
        Cookie trial = signUpAndLogin("demo-" + "a".repeat(32) + "@example.com", Role.CUSTOMER);
        mockMvc.perform(get("/account").cookie(trial)).andExpect(content().string(not(containsString("withdraw-form"))));

        jdbcTemplate.update("UPDATE members SET role = 'ADMIN' WHERE id = ?", customerId);
        withdraw(login("customer@test.com", PASSWORD), PASSWORD).andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/members/me/withdrawal").with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{\"password\":\"x\"}"))
                .andExpect(status().isUnauthorized());
    }

    private long book(String status) {
        long id = reservationService.hold(customerId, slotId, 2);
        setStatus(id, status);
        return id;
    }

    private void setStatus(long reservationId, String status) {
        jdbcTemplate.update("UPDATE reservations SET status = ? WHERE id = ?", status, reservationId);
    }

    private void blocked(Cookie who, String code) throws Exception {
        withdraw(who, PASSWORD).andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value(code));
    }

    private ResultActions withdraw(Cookie who, String password) throws Exception {
        return mockMvc.perform(post("/api/v1/members/me/withdrawal").cookie(who).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"password\":\"" + password + "\"}"));
    }

    private long memberId(String email) {
        return jdbcTemplate.queryForObject("SELECT id FROM members WHERE email = ?", Long.class, email);
    }

    private int count(String table) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }
}

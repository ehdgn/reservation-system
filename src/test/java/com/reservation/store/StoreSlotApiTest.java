package com.reservation.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.time.ZoneId;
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
import com.reservation.reservation.ReservationService;
import com.reservation.slot.CreateSlotsRequest;
import com.reservation.slot.SlotService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

class StoreSlotApiTest extends ApiTestSupport {

    // 앱의 Clock(Asia/Seoul)과 같은 기준으로 날짜를 잡는다. CI 서버는 UTC라 날짜가 하루 다를 수 있음
    private final LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));

    @Autowired ReservationService reservationService;
    @Autowired SlotService slotService;

    @Test
    void owner_creates_store_and_anyone_can_read_it() throws Exception {
        Cookie owner = signUpAndLogin("owner@test.com", Role.OWNER);

        long storeId = createStore(owner);

        // 가게 조회는 로그인 없이 가능 (손님이 둘러보는 화면)
        mockMvc.perform(get("/api/v1/stores/" + storeId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("테스트 식당"));
        mockMvc.perform(get("/api/v1/stores"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1));
    }

    @Test
    void only_owners_can_create_stores() throws Exception {
        Cookie customer = signUpAndLogin("customer@test.com", Role.CUSTOMER);

        // 로그인했지만 역할이 손님 → 403 (인가 실패)
        mockMvc.perform(post("/api/v1/stores").cookie(customer).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(STORE_JSON))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));

        // 로그인 안 함 → 401 (인증 실패)
        mockMvc.perform(post("/api/v1/stores").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(STORE_JSON))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"));
    }

    @Test
    void closing_before_opening_is_rejected() throws Exception {
        Cookie owner = signUpAndLogin("owner@test.com", Role.OWNER);

        mockMvc.perform(post("/api/v1/stores").cookie(owner).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(STORE_JSON.replace("\"closeTime\":\"22:00\"", "\"closeTime\":\"10:00\"")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_INPUT"));
    }

    @Test
    void creating_slots_twice_does_not_duplicate() throws Exception {
        Cookie owner = signUpAndLogin("owner@test.com", Role.OWNER);
        long storeId = createStore(owner);

        // 11:00~22:00, 60분 간격 → 하루 11개 × 2일
        createSlots(owner, storeId, today.plusDays(7), today.plusDays(8))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.created").value(22));
        createSlots(owner, storeId, today.plusDays(7), today.plusDays(8))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.created").value(0));
    }

    // 같은 기간을 동시에 요청하면 "이미 있는 슬롯" 확인을 둘 다 통과할 수 있다. 500이 아니라 409로 끝나고, 슬롯은 한 벌만 생겨야 한다
    @Test
    void concurrent_slot_creation_never_fails_with_500_or_duplicates() throws Exception {
        signUp("owner@test.com", Role.OWNER);
        Cookie owner = login("owner@test.com", PASSWORD);
        long storeId = createStore(owner);
        long ownerId = jdbcTemplate.queryForObject("SELECT id FROM members WHERE email = 'owner@test.com'", Long.class);
        CreateSlotsRequest request = new CreateSlotsRequest(today.plusDays(7), today.plusDays(8));

        int threads = 5;
        AtomicInteger created = new AtomicInteger();
        AtomicInteger alreadyExists = new AtomicInteger();
        Queue<Throwable> unexpected = new ConcurrentLinkedQueue<>();
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        for (int i = 0; i < threads; i++) {
            pool.submit(() -> {
                try {
                    start.await();
                    created.addAndGet(slotService.createSlots(ownerId, storeId, request));
                } catch (BusinessException e) {
                    if (e.getErrorCode() == ErrorCode.SLOT_ALREADY_EXISTS) alreadyExists.incrementAndGet();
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

        assertThat(unexpected).as("500이 될 예상 못 한 예외").isEmpty();
        assertThat(created.get()).as("만들어진 슬롯 합계").isEqualTo(22);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM time_slots", Integer.class)).isEqualTo(22);
    }

    // 사장님 역할이어도 남의 가게는 안 된다 (리소스 소유자 확인)
    @Test
    void owner_cannot_create_slots_for_another_owners_store() throws Exception {
        Cookie owner = signUpAndLogin("owner@test.com", Role.OWNER);
        long storeId = createStore(owner);
        Cookie otherOwner = signUpAndLogin("other@test.com", Role.OWNER);

        createSlots(otherOwner, storeId, today.plusDays(7), today.plusDays(7))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
    }

    @Test
    void slots_cannot_be_created_in_the_past() throws Exception {
        Cookie owner = signUpAndLogin("owner@test.com", Role.OWNER);
        long storeId = createStore(owner);

        createSlots(owner, storeId, today.minusDays(1), today)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_INPUT"));
    }

    @Test
    void slot_list_shows_remaining_seats_after_a_reservation() throws Exception {
        Cookie owner = signUpAndLogin("owner@test.com", Role.OWNER);
        long storeId = createStore(owner);
        LocalDate date = today.plusDays(7);
        createSlots(owner, storeId, date, date);

        mockMvc.perform(get("/api/v1/stores/" + storeId + "/slots").param("date", date.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(11))
                .andExpect(jsonPath("$[0].startTime").value("11:00:00"))
                .andExpect(jsonPath("$[0].remaining").value(20));

        long customerId = idOf(signUp("customer@test.com", Role.CUSTOMER));
        reservationService.hold(customerId, slotId(storeId, date, 0), 2);

        mockMvc.perform(get("/api/v1/stores/" + storeId + "/slots").param("date", date.toString()))
                .andExpect(jsonPath("$[0].remaining").value(18))
                .andExpect(jsonPath("$[1].remaining").value(20));
    }

    @Test
    void slots_of_unknown_store_return_404() throws Exception {
        mockMvc.perform(get("/api/v1/stores/999999/slots").param("date", today.toString()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("RESOURCE_NOT_FOUND"));
    }
}

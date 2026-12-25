package com.reservation.reservation;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.time.LocalDateTime;

import com.reservation.ApiTestSupport;
import com.reservation.member.Role;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

// 시간 조건이 많아 날짜를 고정한다. 실제 날짜를 쓰면 테스트를 돌리는 날에 따라 결과가 달라질 수 있다
class ReservationApiTest extends ApiTestSupport {

    static final LocalDate DAY = LocalDate.of(2027, 3, 8);                              // 방문일
    static final LocalDateTime SLOT_START = DAY.atTime(18, 0);                          // 18:00 슬롯
    static final LocalDateTime OPENS_AT = LocalDateTime.of(2027, 2, 22, 10, 0);        // 3월 예약 오픈: 2월 22일 10:00
    static final LocalDateTime BOOKING_TIME = LocalDateTime.of(2027, 3, 1, 12, 0);      // 평소 예약하는 시각

    Cookie owner;
    Cookie customer;
    long storeId;
    long slotId;

    @BeforeEach
    void setUp() throws Exception {
        clock.setNow(LocalDateTime.of(2027, 2, 20, 12, 0)); // 예약 오픈 전에 사장님이 슬롯을 만들어 둔다
        owner = signUpAndLogin("owner@test.com", Role.OWNER);
        storeId = createStore(owner);
        createSlots(owner, storeId, DAY, DAY).andExpect(status().isCreated());
        slotId = slotId(storeId, DAY, 7); // 18:00
        customer = signUpAndLogin("customer@test.com", Role.CUSTOMER);
        clock.setNow(BOOKING_TIME);
    }

    @Test
    void reservation_holds_seats_for_ten_minutes() throws Exception {
        reserve(customer, slotId, 2)
                .andExpect(status().isCreated())
                .andExpect(header().exists("Location"))
                .andExpect(jsonPath("$.status").value("HOLD"))
                .andExpect(jsonPath("$.depositAmount").value(10_000)) // 1인 5,000원 × 2명
                .andExpect(jsonPath("$.holdExpiresAt").value("2027-03-01T12:10:00"));
    }

    @Test
    void only_customers_can_reserve() throws Exception {
        reserve(owner, slotId, 2)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
    }

    @Test
    void party_larger_than_store_limit_is_rejected() throws Exception {
        reserve(customer, slotId, 7) // 가게 최대 6명
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("PARTY_SIZE_EXCEEDED"));
    }

    // 경계값: 오픈 1초 전은 거절, 오픈 정각은 성공
    @Test
    void booking_opens_exactly_at_the_configured_time() throws Exception {
        clock.setNow(OPENS_AT.minusMinutes(5)); // 입장이 멈추기 직전 마지막 순간. 이 입장권은 오픈 정각에 만료된다
        joinQueue(customer, storeId).andExpect(jsonPath("$.status").value("ADMITTED"));

        clock.setNow(OPENS_AT.minusSeconds(1));
        reserveWithoutQueue(customer, slotId, 2)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("BOOKING_NOT_OPEN"));

        clock.setNow(OPENS_AT);
        reserve(customer, slotId, 2).andExpect(status().isCreated());
    }

    // 시간대를 이미 만든 뒤에 휴무일을 정해도 새 예약은 막힌다
    @Test
    void closed_day_cannot_be_reserved_even_if_slots_exist() throws Exception {
        jdbcTemplate.update("INSERT INTO store_closed_days VALUES (?, 'MONDAY')", storeId); // DAY는 월요일
        reserve(customer, slotId, 2)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("STORE_CLOSED"));

        jdbcTemplate.update("UPDATE store_closed_days SET day_of_week = 'TUESDAY' WHERE store_id = ?", storeId);
        reserve(customer, slotId, 2).andExpect(status().isCreated());
    }

    // 경계값: 시작 1초 전은 성공, 시작 정각부터는 거절
    @Test
    void slot_cannot_be_reserved_once_it_has_started() throws Exception {
        clock.setNow(SLOT_START);
        reserve(customer, slotId, 2)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("SLOT_CLOSED"));

        clock.setNow(SLOT_START.minusSeconds(1));
        reserve(customer, slotId, 2).andExpect(status().isCreated());
    }

    @Test
    void same_member_cannot_hold_the_same_slot_twice_but_can_after_canceling() throws Exception {
        long reservationId = idOf(reserve(customer, slotId, 2).andExpect(status().isCreated()).andReturn());

        reserve(customer, slotId, 2)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("DUPLICATE_RESERVATION"));

        changeStatus(customer, reservationId, "CANCELED").andExpect(status().isOk());
        reserve(customer, slotId, 2).andExpect(status().isCreated()); // 취소한 예약은 유효 예약이 아니다
    }

    // 만료 정각에 EXPIRED로 보이고, 자리도 풀린다 (스케줄러가 아직 치우지 않았어도)
    @Test
    void expired_hold_shows_expired_and_frees_the_seat() throws Exception {
        long reservationId = idOf(reserve(customer, slotId, 2).andExpect(status().isCreated()).andReturn());

        clock.setNow(BOOKING_TIME.plusMinutes(10));
        mockMvc.perform(get("/api/v1/reservations/" + reservationId).cookie(customer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("EXPIRED"));
        mockMvc.perform(get("/api/v1/stores/" + storeId + "/slots").param("date", DAY.toString()))
                .andExpect(jsonPath("$[7].remaining").value(20));
        reserve(customer, slotId, 2).andExpect(status().isCreated());
    }

    // 리소스 소유자 확인: 예약한 손님과 해당 가게 사장님만
    @Test
    void reservation_details_are_visible_only_to_the_customer_and_store_owner() throws Exception {
        long reservationId = idOf(reserve(customer, slotId, 2).andReturn());
        Cookie otherCustomer = signUpAndLogin("other@test.com", Role.CUSTOMER);

        mockMvc.perform(get("/api/v1/reservations/" + reservationId).cookie(customer)).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/reservations/" + reservationId).cookie(owner)).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/reservations/" + reservationId).cookie(otherCustomer))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
    }

    @Test
    void my_reservations_lists_only_my_own() throws Exception {
        Cookie otherCustomer = signUpAndLogin("other@test.com", Role.CUSTOMER);
        reserve(customer, slotId, 2).andExpect(status().isCreated());
        reserve(otherCustomer, slotId, 3).andExpect(status().isCreated());

        mockMvc.perform(get("/api/v1/members/me/reservations").cookie(customer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].partySize").value(2))
                .andExpect(jsonPath("$.content[0].storeName").value("테스트 식당"));
    }

    // 손님 이름·전화번호가 담겨 있어 해당 가게 사장님만 볼 수 있어야 한다
    @Test
    void store_reservation_list_is_only_for_that_store_owner() throws Exception {
        reserve(customer, slotId, 2).andExpect(status().isCreated());
        Cookie otherOwner = signUpAndLogin("other-owner@test.com", Role.OWNER);
        String url = "/api/v1/stores/" + storeId + "/reservations";

        mockMvc.perform(get(url).param("date", DAY.toString()).cookie(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].customerName").value("테스트"))
                .andExpect(jsonPath("$[0].customerPhone").value("010-1234-5678"));
        mockMvc.perform(get(url).param("date", DAY.toString()).cookie(otherOwner)).andExpect(status().isForbidden());
        mockMvc.perform(get(url).param("date", DAY.toString()).cookie(customer)).andExpect(status().isForbidden());
        mockMvc.perform(get(url).param("date", DAY.toString())).andExpect(status().isUnauthorized());
    }

    @Test
    void capacity_cannot_be_reduced_below_active_reservations() throws Exception {
        reserve(customer, slotId, 4).andExpect(status().isCreated());
        Cookie otherOwner = signUpAndLogin("other-owner@test.com", Role.OWNER);

        changeCapacity(owner, 3)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("CAPACITY_BELOW_RESERVED"));
        changeCapacity(owner, 4)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.capacity").value(4))
                .andExpect(jsonPath("$.remaining").value(0));
        changeCapacity(otherOwner, 10).andExpect(status().isForbidden());
    }

    private ResultActions reserve(Cookie who, long slot, int partySize) throws Exception {
        joinQueue(who, storeId);
        return reserveWithoutQueue(who, slot, partySize);
    }

    private ResultActions reserveWithoutQueue(Cookie who, long slot, int partySize) throws Exception {
        return mockMvc.perform(post("/api/v1/reservations").cookie(who).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"slotId":%d,"partySize":%d}
                        """.formatted(slot, partySize)));
    }

    private ResultActions changeStatus(Cookie who, long reservationId, String status) throws Exception {
        return mockMvc.perform(patch("/api/v1/reservations/" + reservationId).cookie(who).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"status":"%s"}
                        """.formatted(status)));
    }

    private ResultActions changeCapacity(Cookie who, int capacity) throws Exception {
        return mockMvc.perform(patch("/api/v1/stores/" + storeId + "/slots/" + slotId).cookie(who).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"capacity":%d}
                        """.formatted(capacity)));
    }
}

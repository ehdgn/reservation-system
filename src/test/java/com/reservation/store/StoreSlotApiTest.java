package com.reservation.store;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.time.ZoneId;

import com.reservation.ApiTestSupport;
import com.reservation.member.Role;
import com.reservation.reservation.ReservationService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;

class StoreSlotApiTest extends ApiTestSupport {

    private static final String STORE_JSON = """
            {"name":"테스트 식당","address":"서울","phone":"02-000-0000",
             "openTime":"11:00","closeTime":"22:00","slotIntervalMinutes":60,
             "defaultCapacity":20,"maxPartySize":6,"depositPerPerson":5000,
             "bookingOpenDaysBefore":14,"bookingOpenTime":"10:00"}
            """;

    // 앱의 Clock(Asia/Seoul)과 같은 기준으로 날짜를 잡는다. CI 서버는 UTC라 날짜가 하루 다를 수 있음
    private final LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));

    @Autowired ReservationService reservationService;
    @Autowired JsonMapper jsonMapper;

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
        String twoDays = slotsJson(today.plusDays(7), today.plusDays(8));

        // 11:00~22:00, 60분 간격 → 하루 11개 × 2일
        createSlots(owner, storeId, twoDays).andExpect(status().isCreated()).andExpect(jsonPath("$.created").value(22));
        createSlots(owner, storeId, twoDays).andExpect(status().isCreated()).andExpect(jsonPath("$.created").value(0));
    }

    // 사장님 역할이어도 남의 가게는 안 된다 (리소스 소유자 확인)
    @Test
    void owner_cannot_create_slots_for_another_owners_store() throws Exception {
        Cookie owner = signUpAndLogin("owner@test.com", Role.OWNER);
        long storeId = createStore(owner);
        Cookie otherOwner = signUpAndLogin("other@test.com", Role.OWNER);

        createSlots(otherOwner, storeId, slotsJson(today.plusDays(7), today.plusDays(7)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
    }

    @Test
    void slots_cannot_be_created_in_the_past() throws Exception {
        Cookie owner = signUpAndLogin("owner@test.com", Role.OWNER);
        long storeId = createStore(owner);

        createSlots(owner, storeId, slotsJson(today.minusDays(1), today))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_INPUT"));
    }

    @Test
    void slot_list_shows_remaining_seats_after_a_reservation() throws Exception {
        Cookie owner = signUpAndLogin("owner@test.com", Role.OWNER);
        long storeId = createStore(owner);
        LocalDate date = today.plusDays(7);
        createSlots(owner, storeId, slotsJson(date, date));

        String slotsBody = mockMvc.perform(get("/api/v1/stores/" + storeId + "/slots").param("date", date.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(11))
                .andExpect(jsonPath("$[0].startTime").value("11:00:00"))
                .andExpect(jsonPath("$[0].remaining").value(20))
                .andReturn().getResponse().getContentAsString();
        long firstSlotId = jsonMapper.readTree(slotsBody).get(0).get("id").asLong();

        long customerId = jsonMapper.readTree(signUp("customer@test.com", Role.CUSTOMER).getResponse().getContentAsString())
                .get("id").asLong();
        reservationService.hold(customerId, firstSlotId, 2);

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

    private long createStore(Cookie owner) throws Exception {
        String body = mockMvc.perform(post("/api/v1/stores").cookie(owner).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(STORE_JSON))
                .andExpect(status().isCreated())
                .andExpect(header().exists("Location"))
                .andReturn().getResponse().getContentAsString();
        return jsonMapper.readTree(body).get("id").asLong();
    }

    private ResultActions createSlots(Cookie owner, long storeId, String json) throws Exception {
        return mockMvc.perform(post("/api/v1/stores/" + storeId + "/slots").cookie(owner).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private String slotsJson(LocalDate from, LocalDate to) {
        return """
                {"from":"%s","to":"%s"}
                """.formatted(from, to);
    }
}

package com.reservation.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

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

    // 예약을 받을 수 없는 설정: 이용 시간이 영업 시간보다 길거나, 예약 여는 날이 없는 달이 있다
    @Test
    void store_that_could_never_take_a_booking_is_rejected() throws Exception {
        Cookie owner = signUpAndLogin("owner@test.com", Role.OWNER);

        for (String json : new String[]{
                STORE_JSON.replace("22:00", "13:00").replace("\"slotIntervalMinutes\":60", "\"slotIntervalMinutes\":240"),
                STORE_JSON.replace("\"bookingOpenDay\":22", "\"bookingOpenDay\":0"),
                STORE_JSON.replace("\"bookingOpenDay\":22", "\"bookingOpenDay\":29")}) {
            createStoreRequest(owner, json).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error.code").value("INVALID_INPUT"));
        }
        createStoreRequest(owner, STORE_JSON.replace("\"bookingOpenDay\":22", "\"bookingOpenDay\":28")).andExpect(status().isCreated());
    }

    @Test
    void stay_defaults_to_the_booking_interval_and_is_validated() throws Exception {
        Cookie owner = signUpAndLogin("owner@test.com", Role.OWNER);
        String stay = STORE_JSON.replace("\"slotIntervalMinutes\":60", "\"slotIntervalMinutes\":60,\"stayMinutes\":%d");

        createStoreRequest(owner, STORE_JSON).andExpect(status().isCreated()).andExpect(jsonPath("$.stayMinutes").value(60));
        createStoreRequest(owner, stay.formatted(90)).andExpect(status().isCreated()).andExpect(jsonPath("$.stayMinutes").value(90));
        createStoreRequest(owner, stay.formatted(0)).andExpect(status().isBadRequest());
        createStoreRequest(owner, stay.formatted(300).replace("22:00", "15:00")).andExpect(status().isBadRequest()); // 영업 시간보다 길다
    }

    private ResultActions createStoreRequest(Cookie owner, String json) throws Exception {
        return mockMvc.perform(post("/api/v1/stores").cookie(owner).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    // 정렬을 받아 주면 응답에 없는 사장님 연락처의 순서가 새어 나가고, 없는 필드 이름은 500이 된다
    @ParameterizedTest
    @CsvSource({
            "온기, 온기 국수",            // 이름
            "종로구, 구름 칼국수",        // 지역
            "성수 국수, 온기 국수",       // 단어가 모두 들어 있는 곳만
            "온기국수, 온기 국수",        // 띄어쓰기가 달라도
            "' 구름   종로 ', 구름 칼국수",
            "CAFE, cafe 50%_할인",        // 대소문자
            "%, cafe 50%_할인",           // 특수 문자는 글자 그대로
            "_, cafe 50%_할인",
            "국수, 구름 칼국수|온기 국수", // 최신순
            "숨긴, ''",                   // 체험 사장님의 가게
            "부산, ''",
            "\\, ''"
    })
    void search_finds_stores_by_name_and_address(String q, String names) throws Exception {
        Cookie owner = signUpAndLogin("owner@test.com", Role.OWNER);
        String[][] stores = {{"온기 국수", "서울 성동구 성수동2가"}, {"구름 칼국수", "서울 종로구 계동"},
                {"cafe 50%_할인", "서울 중구"}, {"숨긴 가게", "서울 중구"}};
        for (String[] store : stores) {
            jdbcTemplate.update("UPDATE stores SET name = ?, address = ?, listed = ? WHERE id = ?",
                    store[0], store[1], !store[0].startsWith("숨긴"), createStore(owner));
        }
        String body = mockMvc.perform(get("/api/v1/stores").param("q", q)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(jsonMapper.readTree(body).get("content").findValuesAsString("name"))
                .containsExactly(names.isEmpty() ? new String[0] : names.split("\\|"));
    }

    @Test
    void too_long_search_is_rejected() throws Exception {
        mockMvc.perform(get("/api/v1/stores").param("q", "가".repeat(51))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_INPUT"));
    }

    @Test
    void list_ignores_requested_sort_and_survives_huge_pages() throws Exception {
        Cookie owner = signUpAndLogin("owner@test.com", Role.OWNER);
        createStore(owner);
        long latest = createStore(owner);

        for (String sort : new String[]{"id,asc", "owner.phone", "nope"}) {
            mockMvc.perform(get("/api/v1/stores").param("sort", sort)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.content[0].id").value(latest));
        }
        mockMvc.perform(get("/api/v1/stores").param("page", "200000000")).andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isEmpty());
    }

    @Test
    void only_the_owner_can_change_store_info() throws Exception {
        Cookie owner = signUpAndLogin("owner@test.com", Role.OWNER);
        long storeId = createStore(owner);

        updateStore(signUpAndLogin("other@test.com", Role.OWNER), storeId, "뺏은 식당").andExpect(status().isForbidden());
        updateStore(signUpAndLogin("customer@test.com", Role.CUSTOMER), storeId, "뺏은 식당").andExpect(status().isForbidden());
        updateStore(owner, storeId, " ").andExpect(status().isBadRequest());
        updateStore(owner, storeId, "새 이름").andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/stores/" + storeId))
                .andExpect(jsonPath("$.name").value("새 이름"))
                .andExpect(jsonPath("$.address").value("서울 마포구"))
                .andExpect(jsonPath("$.phone").value("02-111-2222"))
                .andExpect(jsonPath("$.depositPerPerson").value(5000));
    }

    private ResultActions updateStore(Cookie who, long storeId, String name) throws Exception {
        return mockMvc.perform(patch("/api/v1/stores/" + storeId).cookie(who).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"name":"%s","address":"서울 마포구","phone":"02-111-2222"}
                        """.formatted(name)));
    }

    // 2027-03-08은 월요일
    @Test
    void closed_days_are_skipped_when_creating_slots() throws Exception {
        clock.setNow(java.time.LocalDateTime.of(2027, 3, 1, 12, 0));
        Cookie owner = signUpAndLogin("owner@test.com", Role.OWNER);
        long storeId = createStore(owner);
        changeClosedDays(owner, storeId, "\"MONDAY\",\"TUESDAY\"").andExpect(status().isOk())
                .andExpect(jsonPath("$.closedDays[0]").value("MONDAY")).andExpect(jsonPath("$.closedDays[1]").value("TUESDAY"));

        LocalDate monday = LocalDate.of(2027, 3, 8);
        createSlots(owner, storeId, monday, monday.plusDays(2)).andExpect(status().isCreated());
        Integer days = jdbcTemplate.queryForObject("SELECT COUNT(DISTINCT slot_date) FROM time_slots WHERE store_id = ?", Integer.class, storeId);
        org.assertj.core.api.Assertions.assertThat(days).isEqualTo(1); // 수요일만

        updateStore(owner, storeId, "새 이름").andExpect(status().isOk()) // 휴무일을 보내지 않으면 그대로
                .andExpect(jsonPath("$.closedDays.length()").value(2));
        changeClosedDays(owner, storeId, "\"SUNDAY\"").andExpect(jsonPath("$.closedDays.length()").value(1))
                .andExpect(jsonPath("$.closedDays[0]").value("SUNDAY"));
        changeClosedDays(owner, storeId, "").andExpect(jsonPath("$.closedDays").isEmpty());
    }

    @Test
    void owner_can_close_and_reopen_a_single_date() throws Exception {
        LocalDate day = LocalDate.of(2027, 3, 8);
        clock.setNow(day.minusDays(7).atTime(12, 0));
        Cookie owner = signUpAndLogin("owner@test.com", Role.OWNER);
        Cookie customer = signUpAndLogin("customer@test.com", Role.CUSTOMER);
        long storeId = createStore(owner);
        createSlots(owner, storeId, day, day).andExpect(status().isCreated());

        holiday(put(holidayUrl(storeId, day)), signUpAndLogin("other@test.com", Role.OWNER)).andExpect(status().isForbidden());
        holiday(put(holidayUrl(storeId, day)), customer).andExpect(status().isForbidden());
        holiday(put(holidayUrl(storeId, day.minusDays(8))), owner).andExpect(status().isBadRequest());
        holiday(put("/api/v1/stores/" + storeId + "/holidays/tomorrow"), owner).andExpect(status().isBadRequest());
        holiday(put(holidayUrl(storeId, day)), owner).andExpect(status().isNoContent());
        holiday(put(holidayUrl(storeId, day)), owner).andExpect(status().isNoContent()); // 두 번 눌러도 같은 결과

        mockMvc.perform(get("/api/v1/stores/" + storeId)).andExpect(jsonPath("$.holidays.length()").value(1))
                .andExpect(jsonPath("$.holidays[0]").value("2027-03-08"));
        joinQueue(customer, storeId);
        book(customer, slotId(storeId, day, 0)).andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("STORE_CLOSED"));

        holiday(delete(holidayUrl(storeId, day)), signUpAndLogin("other2@test.com", Role.OWNER)).andExpect(status().isForbidden());
        holiday(delete(holidayUrl(storeId, day)), owner).andExpect(status().isNoContent());
        book(customer, slotId(storeId, day, 0)).andExpect(status().isCreated());
    }

    private String holidayUrl(long storeId, LocalDate date) {
        return "/api/v1/stores/" + storeId + "/holidays/" + date;
    }

    private ResultActions holiday(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request, Cookie who) throws Exception {
        return mockMvc.perform(request.cookie(who).with(csrf()));
    }

    private ResultActions book(Cookie who, long slotId) throws Exception {
        return mockMvc.perform(post("/api/v1/reservations").cookie(who).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"slotId\":%d,\"partySize\":2}".formatted(slotId)));
    }

    @Test
    void store_cannot_be_closed_every_day_or_on_an_unknown_day() throws Exception {
        Cookie owner = signUpAndLogin("owner@test.com", Role.OWNER);
        long storeId = createStore(owner);
        changeClosedDays(owner, storeId, "\"MONDAY\",\"TUESDAY\",\"WEDNESDAY\",\"THURSDAY\",\"FRIDAY\",\"SATURDAY\",\"SUNDAY\"")
                .andExpect(status().isBadRequest());
        changeClosedDays(owner, storeId, "\"HOLIDAY\"").andExpect(status().isBadRequest());
        changeClosedDays(owner, storeId, "null").andExpect(status().isBadRequest());
        createStoreRequest(owner, STORE_JSON.replace("\"bookingOpenDay\"", "\"closedDays\":[\"MONDAY\"],\"bookingOpenDay\""))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.closedDays[0]").value("MONDAY"));
    }

    private ResultActions changeClosedDays(Cookie who, long storeId, String days) throws Exception {
        return mockMvc.perform(patch("/api/v1/stores/" + storeId).cookie(who).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"식당\",\"address\":\"서울\",\"phone\":\"02-111-2222\",\"closedDays\":[" + days + "]}"));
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

    // 막지 않으면 서기 9000년까지 만들어 DB를 채울 수 있다
    @Test
    void slots_cannot_be_created_further_than_bookings_can_open() throws Exception {
        Cookie owner = signUpAndLogin("owner@test.com", Role.OWNER);
        long storeId = createStore(owner);

        createSlots(owner, storeId, today.plusDays(90), today.plusDays(90)).andExpect(status().isCreated());
        createSlots(owner, storeId, today, today.plusDays(61)).andExpect(status().isCreated()); // 두 달 치
        createSlots(owner, storeId, today, today.plusDays(62)).andExpect(status().isBadRequest());
        createSlots(owner, storeId, today.plusDays(90), today.plusDays(91))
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

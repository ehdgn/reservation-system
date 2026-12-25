package com.reservation.view;

import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;

import com.reservation.ApiTestSupport;
import com.reservation.member.Role;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

// 화면이 열리는지, 누가 볼 수 있는지, 서버가 그리는 값이 맞는지. 버튼을 눌렀을 때의 동작은 REST API 테스트가 맡는다
class PageTest extends ApiTestSupport {

    static final LocalDate DAY = LocalDate.of(2027, 3, 8);
    static final LocalDateTime NOW = LocalDateTime.of(2027, 3, 1, 12, 0);

    Cookie owner;
    Cookie customer;
    long storeId;
    long reservationId;

    @BeforeEach
    void setUp() throws Exception {
        clock.setNow(NOW);
        owner = signUpAndLogin("owner@test.com", Role.OWNER);
        customer = signUpAndLogin("customer@test.com", Role.CUSTOMER);
        storeId = createStore(owner);
        createSlots(owner, storeId, DAY, DAY).andExpect(status().isCreated());
        joinQueue(customer, storeId).andExpect(status().isCreated());
        reservationId = idOf(mockMvc.perform(post("/api/v1/reservations").cookie(customer).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"slotId":%d,"partySize":2}
                                """.formatted(slotId(storeId, DAY, 7))))
                .andExpect(status().isCreated()).andReturn());
    }

    // 끼워 넣은 스크립트를 브라우저가 실행하지 않게 하는 설정. unsafe-inline을 허락하면 소용이 없어진다
    @Test
    void pages_only_run_our_own_scripts() throws Exception {
        mockMvc.perform(get("/stores")).andExpect(header().string("Content-Security-Policy",
                allOf(containsString("default-src 'self'"), not(containsString("unsafe")))));
    }

    @Test
    void anyone_can_browse_stores_and_slots() throws Exception {
        for (String path : new String[]{"/", "/stores"}) {
            mockMvc.perform(get(path)).andExpect(status().isOk()).andExpect(content().string(containsString("테스트 식당")));
        }
        mockMvc.perform(get("/stores/" + storeId).param("date", DAY.toString())).andExpect(status().isOk())
                .andExpect(content().string(allOf(containsString("18자리"), containsString("20자리"),
                        containsString("로그인하고 예약하기"))));
    }

    // 지금은 3월 1일이고 4월 예약은 3월 22일에 열린다. 아직 못 여는 달도 언제 열리는지 보여준다
    @Test
    void dates_are_grouped_by_month_with_the_opening_time() throws Exception {
        String day = "/stores/" + storeId + "?date=2027-";
        mockMvc.perform(get("/stores/" + storeId)).andExpect(content().string(allOf(
                containsString("예약 받는 중"), containsString("3월 22일 10:00에 열림"), containsString("매달"),
                containsString(day + "03-31"), containsString(day + "04-01"), not(containsString(day + "04-02")))));
        mockMvc.perform(get("/stores/" + storeId).param("date", "2027-04-10")).andExpect(content().string(allOf(
                containsString(day + "04-30"), not(containsString(day + "05-01")), not(containsString(day + "03-02")))));
        mockMvc.perform(get("/owner/stores/" + storeId).cookie(owner)).andExpect(content().string(containsString("value=\"2027-04-30\"")));
    }

    // 자바는 10억 년까지 받지만 MySQL은 9999년까지라, 그 밖의 날짜를 넣으면 500이 났다
    @Test
    void absurd_dates_are_bad_requests() throws Exception {
        for (String date : new String[]{"-999999999-01-01", "+999999999-12-31", "0000-01-01", "abc"}) {
            mockMvc.perform(get("/stores/" + storeId).param("date", date)).andExpect(status().isBadRequest());
            mockMvc.perform(get("/owner/stores/" + storeId).param("date", date).cookie(owner)).andExpect(status().isBadRequest());
            mockMvc.perform(get("/api/v1/stores/" + storeId + "/slots").param("date", date)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error.code").value("INVALID_INPUT"));
            mockMvc.perform(delete("/api/v1/stores/" + storeId + "/holidays/" + date).cookie(owner).with(csrf())).andExpect(status().isBadRequest());
        }
        for (String date : new String[]{"", "0001-01-01", "9999-12-31"}) {
            mockMvc.perform(get("/stores/" + storeId).param("date", date)).andExpect(status().isOk());
        }
    }

    @Test
    void search_keeps_the_words_on_the_next_page_and_escapes_them() throws Exception {
        for (int i = 0; i < 20; i++) createStore(owner); // 21곳이면 두 쪽
        mockMvc.perform(get("/stores").param("q", "테스트 식당&page=9")).andExpect(content().string(containsString("맞는 식당이 없습니다")));
        mockMvc.perform(get("/stores").param("q", "테스트 식당")).andExpect(content().string(allOf(
                containsString("검색 결과 21곳"), containsString("value=\"테스트 식당\""),
                containsString("q=%ED%85%8C%EC%8A%A4%ED%8A%B8%20%EC%8B%9D%EB%8B%B9&amp;page=1"))));
        mockMvc.perform(get("/stores").param("q", "\"><script>")).andExpect(status().isOk())
                .andExpect(content().string(not(containsString("\"><script>"))));
        mockMvc.perform(get("/stores").param("q", "가".repeat(51))).andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML));
    }

    @Test
    void home_puts_stores_with_paid_reservations_first() throws Exception {
        for (int i = 1; i <= 4; i++) createStore(owner); // 더 새로운 가게 4곳에 밀려 첫 화면에서 빠진다
        String link = "href=\"/stores/" + storeId + "\"";
        mockMvc.perform(get("/")).andExpect(content().string(not(containsString(link)))); // 아직 결제하지 않은 예약은 세지 않는다

        jdbcTemplate.update("UPDATE reservations SET status = 'CONFIRMED', created_at = ? WHERE id = ?", NOW, reservationId);
        mockMvc.perform(get("/")).andExpect(content().string(not(containsString(link)))); // 순위는 5분 동안 그대로
        redisTemplate.delete("store:popular"); // 5분이 지난 상황
        mockMvc.perform(get("/")).andExpect(content().string(containsString(link)));
        jdbcTemplate.update("UPDATE stores SET name = '이름 바꾼 식당' WHERE id = ?", storeId);
        mockMvc.perform(get("/")).andExpect(content().string(containsString("이름 바꾼 식당"))); // 가게 정보는 바로 바뀐다
        redisTemplate.delete("store:popular");

        clock.setNow(NOW.plusDays(31)); // 30일이 지나면 세지 않는다
        mockMvc.perform(get("/")).andExpect(content().string(not(containsString(link))));
    }

    @ParameterizedTest
    @CsvSource({"10:59, '준비 중, 11:00 오픈'", "11:00, 11:00~22:00", "21:59, 11:00~22:00", "22:00, '준비 중, 내일 11:00 오픈'"})
    void closed_stores_show_when_they_open(LocalTime time, String text) throws Exception {
        clock.setNow(NOW.with(time));
        for (String path : new String[]{"/", "/stores"}) {
            mockMvc.perform(get(path)).andExpect(content().string(containsString(">" + text + "<")));
        }
    }

    // 가게마다 휴무일을 따로 조회하면(N+1) 가게 수만큼 쿼리가 늘어난다
    @Test
    void store_list_reads_closed_days_in_one_query(@Autowired jakarta.persistence.EntityManagerFactory factory) throws Exception {
        var stats = factory.unwrap(org.hibernate.SessionFactory.class).getStatistics();
        stats.setStatisticsEnabled(true);
        stats.clear(); // 먼저 돈 테스트가 센 쿼리가 남아 있을 수 있다
        try {
            mockMvc.perform(get("/stores"));
            long one = stats.getPrepareStatementCount();
            for (int i = 0; i < 4; i++) createStore(owner);
            stats.clear();
            mockMvc.perform(get("/stores"));
            org.assertj.core.api.Assertions.assertThat(stats.getPrepareStatementCount()).isEqualTo(one);
        } finally {
            stats.setStatisticsEnabled(false);
        }
    }

    // NOW는 월요일. 월·화를 쉬면 수요일에 연다
    @Test
    void closed_days_are_shown_and_hide_the_times() throws Exception {
        jdbcTemplate.update("INSERT INTO store_closed_days VALUES (?, 'MONDAY'), (?, 'TUESDAY')", storeId, storeId);
        mockMvc.perform(get("/stores")).andExpect(content().string(containsString("오늘 휴무, 수요일 11:00 오픈")));
        mockMvc.perform(get("/stores/" + storeId).param("date", DAY.toString())).andExpect(status().isOk())
                .andExpect(content().string(allOf(containsString("매주 월, 화 휴무"), containsString("가게가 쉬는 날입니다"), not(containsString("자리</span>")))));
        mockMvc.perform(get("/owner").cookie(owner)).andExpect(content().string(containsString("오늘 휴무")));
        // 이미 받은 예약은 사장님에게 그대로 보인다
        mockMvc.perform(get("/owner/stores/" + storeId).param("date", DAY.toString()).cookie(owner))
                .andExpect(content().string(allOf(containsString("매주 쉬는 요일입니다"), containsString("data-reservation-id=\"" + reservationId + "\""))));
    }

    // 하루만 쉬는 날도 손님에게 똑같이 보이고, 7일이 넘으면 요일 대신 날짜로 알려준다
    @Test
    void a_single_holiday_is_shown() throws Exception {
        for (int i = 0; i < 8; i++) jdbcTemplate.update("INSERT INTO store_holidays VALUES (?, ?)", storeId, NOW.toLocalDate().plusDays(i));
        mockMvc.perform(get("/stores")).andExpect(content().string(containsString("오늘 휴무, " + NOW.plusDays(8).getMonthValue() + "월 " + NOW.plusDays(8).getDayOfMonth() + "일 11:00 오픈")));
        mockMvc.perform(get("/stores/" + storeId)).andExpect(content().string(containsString("가게가 쉬는 날입니다")));
        mockMvc.perform(get("/owner/stores/" + storeId).cookie(owner)).andExpect(status().isOk())
                .andExpect(content().string(allOf(containsString("쉬기로 한 날입니다"), containsString("다시 예약받기"), containsString("쉬기로 한 날:"))));
    }

    @Test
    void started_times_are_not_offered() throws Exception {
        clock.setNow(DAY.atTime(18, 0));
        mockMvc.perform(get("/stores/" + storeId)).andExpect(status().isOk())
                .andExpect(content().string(allOf(not(containsString("<strong>18:00</strong>")), containsString("<strong>19:00</strong>"))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/login", "/signup", "/css/app.css", "/js/app.js", "/js/booking.js", "/favicon.svg"})
    void public_pages_and_files_open_without_login(String path) throws Exception {
        mockMvc.perform(get(path)).andExpect(status().isOk());
    }

    @Test
    void visitors_are_told_it_is_a_demo_and_can_try_without_sign_up() throws Exception {
        mockMvc.perform(get("/")).andExpect(content().string(containsString("포트폴리오용 데모입니다")));
        mockMvc.perform(get("/login")).andExpect(content().string(allOf(
                containsString("data-trial=\"CUSTOMER\""), containsString("data-trial=\"OWNER\""))));
    }

    @Test
    void owner_sign_up_link_selects_the_owner_role() throws Exception {
        mockMvc.perform(get("/signup?role=OWNER")).andExpect(content().string(containsString("value=\"OWNER\" checked")));
        mockMvc.perform(get("/signup")).andExpect(content().string(not(containsString("value=\"OWNER\" checked"))));
    }

    @Test
    void pages_that_need_login_send_visitors_to_the_login_page() throws Exception {
        mockMvc.perform(get("/reservations?page=1")).andExpect(redirectedUrl("/login?next=%2Freservations%3Fpage%3D1"));
        mockMvc.perform(get("/owner")).andExpect(redirectedUrl("/login?next=%2Fowner"));
        mockMvc.perform(get("/api/v1/members/me")).andExpect(status().isUnauthorized()); // API는 그대로 401
    }

    @Test
    void wrong_role_or_other_owner_cannot_open_owner_pages() throws Exception {
        mockMvc.perform(get("/owner/stores/" + storeId).cookie(customer)).andExpect(status().isForbidden());
        mockMvc.perform(get("/reservations").cookie(owner)).andExpect(status().isForbidden());

        Cookie other = signUpAndLogin("other@test.com", Role.OWNER);
        mockMvc.perform(get("/owner/stores/" + storeId).cookie(other)).andExpect(status().isForbidden())
                .andExpect(content().string(allOf(containsString("볼 수 없는 페이지"), not(containsString("010-1234-5678")))));
    }

    @Test
    void my_reservations_show_how_much_is_refunded() throws Exception {
        mockMvc.perform(get("/reservations").cookie(customer)).andExpect(status().isOk())
                .andExpect(content().string(allOf(containsString("결제 대기"), containsString("결제하기"),
                        containsString("3월 8일 (월) 18:00"))));

        jdbcTemplate.update("UPDATE reservations SET status = 'CONFIRMED' WHERE id = ?", reservationId);
        mockMvc.perform(get("/reservations").cookie(customer))
                .andExpect(content().string(allOf(containsString("예약 확정"), containsString("data-refund=\"10000\""),
                        containsString("다가오는 예약"), containsString("7일 뒤"), not(containsString("지난 예약")))));

        clock.setNow(DAY.atTime(17, 0)); // 24시간 이내
        mockMvc.perform(get("/reservations").cookie(customer))
                .andExpect(content().string(allOf(containsString("data-refund=\"5000\""), containsString("예약 취소"))));

        clock.setNow(DAY.atTime(18, 0)); // 시작함
        mockMvc.perform(get("/reservations").cookie(customer))
                .andExpect(content().string(allOf(not(containsString("예약 취소")), containsString("지난 예약"), not(containsString("다가오는 예약")))));
    }

    @Test
    void owner_sees_reservations_and_can_mark_visits_only_after_the_start() throws Exception {
        jdbcTemplate.update("UPDATE reservations SET status = 'CONFIRMED' WHERE id = ?", reservationId);
        String url = "/owner/stores/" + storeId + "?date=" + DAY;

        mockMvc.perform(get("/owner").cookie(owner))
                .andExpect(content().string(allOf(containsString("테스트 식당"), containsString("오늘 예약 없음"))));
        clock.setNow(DAY.atTime(9, 0));
        mockMvc.perform(get("/owner").cookie(owner)).andExpect(content().string(containsString("오늘 1팀, 2명")));
        clock.setNow(NOW);
        mockMvc.perform(get(url).cookie(owner)).andExpect(status().isOk())
                .andExpect(content().string(allOf(containsString("테스트 2명"), containsString("손님 1팀, 모두 2명"), containsString("010-1234-5678"),
                        containsString("data-status=\"CANCELED\""), not(containsString("data-status=\"NO_SHOW\"")))));

        clock.setNow(DAY.atTime(18, 0));
        mockMvc.perform(get(url).cookie(owner)).andExpect(content().string(containsString("data-status=\"NO_SHOW\"")));
        jdbcTemplate.update("UPDATE reservations SET status = 'NO_SHOW' WHERE id = ?", reservationId);
        mockMvc.perform(get(url).cookie(owner)).andExpect(content().string(containsString("방문으로 고치기")));
        mockMvc.perform(get("/owner/stores/new").cookie(owner)).andExpect(status().isOk());
    }

    @Test
    void restricted_customer_is_told_before_waiting_in_line() throws Exception {
        jdbcTemplate.update("UPDATE members SET restricted_until = ? WHERE email = 'customer@test.com'", NOW.plusDays(3));

        mockMvc.perform(get("/stores/" + storeId).param("date", DAY.toString()).cookie(customer))
                .andExpect(content().string(allOf(containsString("3월 4일 12시 00분"), not(containsString("예약하기</button>")))));

        clock.setNow(NOW.plusDays(3));
        mockMvc.perform(get("/stores/" + storeId).param("date", DAY.toString()).cookie(customer))
                .andExpect(content().string(allOf(not(containsString("id=\"restriction\"")), containsString("예약하기</button>"))));
    }

    @Test
    void errors_are_shown_as_a_page() throws Exception {
        mockMvc.perform(get("/stores/999999999")).andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                .andExpect(content().string(containsString("찾을 수 없는 페이지")));
        mockMvc.perform(get("/stores/" + storeId).param("date", "abc")).andExpect(status().isBadRequest())
                .andExpect(content().string(containsString("주소를 확인해 주세요")));
    }

    // 브라우저가 보내는 Accept면 오류 화면, 그 밖(fetch, k6)에는 약속한 JSON
    @Test
    void unknown_address_is_a_page_for_browsers_and_json_for_others() throws Exception {
        String browser = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8";
        for (String path : new String[]{"/no-such-page", "/payments/no-such-order"}) {
            mockMvc.perform(get(path).cookie(customer).header("Accept", browser)).andExpect(status().isNotFound())
                    .andExpect(content().string(containsString("찾을 수 없는 페이지")));
            mockMvc.perform(get(path).cookie(customer).header("Accept", "*/*")).andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.error.code").value("RESOURCE_NOT_FOUND"));
        }
    }

    @Test
    void store_name_is_escaped() throws Exception {
        jdbcTemplate.update("UPDATE stores SET name = '<script>alert(1)</script>' WHERE id = ?", storeId);

        for (String path : new String[]{"/", "/stores", "/stores/" + storeId}) {
            mockMvc.perform(get(path)).andExpect(content().string(allOf(
                    not(containsString("<script>alert(1)")), containsString("&lt;script&gt;alert(1)"))));
        }
    }
}

package com.reservation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;

import com.reservation.member.Role;
import com.reservation.notice.FakeMailSender;
import com.reservation.payment.FakePaymentClient;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.json.JsonMapper;

// API 테스트 공통: 실제 MySQL·Redis로 앱을 띄우고, 회원가입·로그인·가게·슬롯 준비 도우미를 제공한다
@Import({TestcontainersConfiguration.class, TestClockConfiguration.class, FakePaymentClient.class, FakeMailSender.class})
@SpringBootTest
@AutoConfigureMockMvc
public abstract class ApiTestSupport {

    protected static final String PASSWORD = "password123";

    // 11:00~22:00 60분 간격(하루 11개), 기본 정원 20, 최대 6명, 1인 예약금 5,000원, 방문 14일 전 10:00 예약 오픈
    protected static final String STORE_JSON = """
            {"name":"테스트 식당","address":"서울","phone":"02-000-0000",
             "openTime":"11:00","closeTime":"22:00","slotIntervalMinutes":60,
             "defaultCapacity":20,"maxPartySize":6,"depositPerPerson":5000,
             "bookingOpenDaysBefore":14,"bookingOpenTime":"10:00"}
            """;

    @Autowired protected MockMvc mockMvc;
    @Autowired protected JdbcTemplate jdbcTemplate;
    @Autowired protected MutableClock clock;
    @Autowired protected JsonMapper jsonMapper;
    @Autowired protected org.springframework.data.redis.core.StringRedisTemplate redisTemplate;

    // 테스트끼리 데이터·시각이 섞이지 않도록 정리한다. 데이터는 외래키 순서(자식 → 부모)대로 비운다
    @AfterEach
    void cleanUpData() {
        clock.reset();
        redisTemplate.delete("store:popular");
        redisTemplate.delete(redisTemplate.keys("limit:*"));
        redisTemplate.delete(redisTemplate.keys("password-reset:*"));
        jdbcTemplate.execute("DELETE FROM notices");
        jdbcTemplate.execute("DELETE FROM vacancy_watches");
        jdbcTemplate.execute("DELETE FROM payments");
        jdbcTemplate.execute("DELETE FROM reservations");
        jdbcTemplate.execute("DELETE FROM time_slots");
        jdbcTemplate.execute("DELETE FROM stores");
        jdbcTemplate.execute("DELETE FROM members");
    }

    protected MvcResult signUp(String email, Role role) throws Exception {
        return mockMvc.perform(post("/api/v1/members").with(csrf()).with(from(email))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"%s","name":"테스트","phone":"010-1234-5678","role":"%s"}
                                """.formatted(email, PASSWORD, role)))
                .andExpect(status().isCreated())
                .andReturn();
    }

    // 로그인하면 Spring Session이 SESSION 쿠키를 준다. 이후 요청에 이 쿠키를 붙이면 로그인 상태
    protected Cookie login(String email, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/sessions").with(csrf()).with(from(email))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"%s"}
                                """.formatted(email, password)))
                .andExpect(status().isOk())
                .andReturn();
        Cookie session = result.getResponse().getCookie("SESSION");
        assertThat(session).as("로그인 후 SESSION 쿠키").isNotNull();
        return session;
    }

    protected Cookie signUpAndLogin(String email, Role role) throws Exception {
        signUp(email, role);
        return login(email, PASSWORD);
    }

    // 손님마다 다른 곳에서 접속한 것으로 한다. 한 주소에서 많이 가입하면 막힌다 (AttemptLimiter)
    private static RequestPostProcessor from(String address) {
        return request -> {
            request.setRemoteAddr(address);
            return request;
        };
    }

    // 예약하려면 먼저 대기열을 거쳐야 한다. 한산하면 줄을 서자마자 입장한다
    protected ResultActions joinQueue(Cookie customer, long storeId) throws Exception {
        return mockMvc.perform(post("/api/v1/stores/" + storeId + "/queue-tickets").cookie(customer).with(csrf()));
    }

    protected long idOf(MvcResult result) throws Exception {
        return jsonMapper.readTree(result.getResponse().getContentAsString()).get("id").asLong();
    }

    protected long createStore(Cookie owner) throws Exception {
        return idOf(mockMvc.perform(post("/api/v1/stores").cookie(owner).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(STORE_JSON))
                .andExpect(status().isCreated())
                .andExpect(header().exists("Location"))
                .andReturn());
    }

    protected ResultActions createSlots(Cookie owner, long storeId, LocalDate from, LocalDate to) throws Exception {
        return mockMvc.perform(post("/api/v1/stores/" + storeId + "/slots").cookie(owner).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"from":"%s","to":"%s"}
                        """.formatted(from, to)));
    }

    // 그 날짜의 index번째 슬롯 ID (0 = 11:00, 7 = 18:00)
    protected long slotId(long storeId, LocalDate date, int index) throws Exception {
        String body = mockMvc.perform(get("/api/v1/stores/" + storeId + "/slots").param("date", date.toString()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return jsonMapper.readTree(body).get(index).get("id").asLong();
    }
}

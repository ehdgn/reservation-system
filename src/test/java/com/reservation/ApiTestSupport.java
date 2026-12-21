package com.reservation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.reservation.member.Role;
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

// API 테스트 공통: 실제 MySQL·Redis로 앱을 띄우고, 회원가입·로그인 도우미를 제공한다
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
public abstract class ApiTestSupport {

    protected static final String PASSWORD = "password123";

    @Autowired protected MockMvc mockMvc;
    @Autowired protected JdbcTemplate jdbcTemplate;

    // 테스트끼리 데이터가 섞이지 않도록 외래키 순서(자식 → 부모)대로 비운다
    @AfterEach
    void cleanUpData() {
        jdbcTemplate.execute("DELETE FROM payments");
        jdbcTemplate.execute("DELETE FROM reservations");
        jdbcTemplate.execute("DELETE FROM time_slots");
        jdbcTemplate.execute("DELETE FROM stores");
        jdbcTemplate.execute("DELETE FROM members");
    }

    protected MvcResult signUp(String email, Role role) throws Exception {
        return mockMvc.perform(post("/api/v1/members").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"%s","name":"테스트","phone":"010-1234-5678","role":"%s"}
                                """.formatted(email, PASSWORD, role)))
                .andExpect(status().isCreated())
                .andReturn();
    }

    // 로그인하면 Spring Session이 SESSION 쿠키를 준다. 이후 요청에 이 쿠키를 붙이면 로그인 상태
    protected Cookie login(String email, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/sessions").with(csrf())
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
}

package com.reservation.member;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.reservation.ApiTestSupport;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;

class AuthApiTest extends ApiTestSupport {

    @Autowired StringRedisTemplate redisTemplate;

    @Test
    void sign_up_login_me_and_logout() throws Exception {
        Cookie session = signUpAndLogin("customer@test.com", Role.CUSTOMER);

        mockMvc.perform(get("/api/v1/members/me").cookie(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("customer@test.com"))
                .andExpect(jsonPath("$.role").value("CUSTOMER"));

        mockMvc.perform(delete("/api/v1/sessions/current").cookie(session).with(csrf()))
                .andExpect(status().isNoContent());

        // 로그아웃한 세션 쿠키로는 더 이상 로그인 상태가 아니다
        mockMvc.perform(get("/api/v1/members/me").cookie(session))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"));
    }

    // CLAUDE.md "서버 메모리에 사용자 상태 금지" 확인: 로그인 정보가 Redis에 있고, 비밀번호 해시는 들어가지 않는다
    @Test
    void session_is_stored_in_redis_without_password_hash() throws Exception {
        Cookie session = signUpAndLogin("customer@test.com", Role.CUSTOMER);

        String sessionId = new String(Base64.getDecoder().decode(session.getValue()), StandardCharsets.UTF_8);
        String key = "spring:session:sessions:" + sessionId;
        assertThat(redisTemplate.hasKey(key)).as("Redis에 세션이 있어야 함").isTrue();

        String stored = redisTemplate.opsForHash().entries(key).values().toString();
        // 이메일이 보인다 = 세션 내용을 제대로 읽고 있다. 그래야 아래 "해시 없음" 검사가 의미 있다 (아무것도 못 읽으면 항상 통과하므로)
        assertThat(stored).as("세션에 로그인 회원 정보가 있어야 함").contains("customer@test.com");
        assertThat(stored).as("세션에 비밀번호 해시가 없어야 함").doesNotContain("{bcrypt}");
    }

    // 로그인 버튼을 빠르게 여러 번 누른 상황. 같은 세션 쿠키를 든 로그인이 동시에 와도 500이 나면 안 된다 (5주차 k6 측정 중 발견)
    @Test
    void concurrent_logins_with_the_same_session_all_succeed() throws Exception {
        Cookie oldSession = signUpAndLogin("customer@test.com", Role.CUSTOMER);
        int threads = 10;
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Cookie>> logins = new ArrayList<>();

        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            for (int i = 0; i < threads; i++) {
                logins.add(pool.submit(() -> {
                    start.await();
                    return mockMvc.perform(post("/api/v1/sessions").cookie(oldSession).with(csrf())
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content("""
                                            {"email":"customer@test.com","password":"%s"}
                                            """.formatted(PASSWORD)))
                            .andExpect(status().isOk())
                            .andReturn().getResponse().getCookie("SESSION");
                }));
            }
            start.countDown();
            for (Future<Cookie> login : logins) {
                Cookie newSession = login.get(30, TimeUnit.SECONDS); // 요청 하나라도 실패하면 여기서 예외
                assertThat(newSession).as("새 세션 쿠키").isNotNull();
                mockMvc.perform(get("/api/v1/members/me").cookie(newSession)).andExpect(status().isOk());
            }
        }

        // 세션 고정 공격 방지: 로그인 전에 쓰던 세션 ID는 더 이상 통하지 않는다
        mockMvc.perform(get("/api/v1/members/me").cookie(oldSession)).andExpect(status().isUnauthorized());
    }

    @Test
    void wrong_password_and_unknown_email_get_the_same_error() throws Exception {
        signUp("customer@test.com", Role.CUSTOMER);

        // 둘을 다르게 응답하면 "이 이메일은 가입되어 있다"는 정보를 흘리게 된다
        for (String[] credentials : new String[][]{{"customer@test.com", "wrong-password"}, {"nobody@test.com", PASSWORD}}) {
            mockMvc.perform(post("/api/v1/sessions").with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"email":"%s","password":"%s"}
                                    """.formatted(credentials[0], credentials[1])))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.error.code").value("LOGIN_FAILED"));
        }
    }

    @Test
    void duplicate_email_is_rejected() throws Exception {
        signUp("customer@test.com", Role.CUSTOMER);

        mockMvc.perform(post("/api/v1/members").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"customer@test.com","password":"password123","name":"다른 사람","phone":"010-9999-9999","role":"CUSTOMER"}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("EMAIL_DUPLICATED"));
    }

    // 한글은 한 글자가 3바이트라 글자 수 제한(64자)만으로는 BCrypt의 72바이트를 넘을 수 있다
    @Test
    void password_longer_than_72_bytes_is_rejected_not_500() throws Exception {
        String json = """
                {"email":"customer@test.com","password":"%s","name":"테스트","phone":"010-1234-5678","role":"CUSTOMER"}
                """;
        mockMvc.perform(post("/api/v1/members").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json.formatted("가".repeat(25))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_INPUT"));
        mockMvc.perform(post("/api/v1/members").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json.formatted("가".repeat(24))))
                .andExpect(status().isCreated());
        login("customer@test.com", "가".repeat(24));
    }

    @Test
    void invalid_sign_up_input_returns_400_with_field_details() throws Exception {
        mockMvc.perform(post("/api/v1/members").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"not-an-email","password":"short","name":"","phone":"01012345678","role":"CUSTOMER"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_INPUT"))
                .andExpect(jsonPath("$.error.details").isNotEmpty());
    }

    @Test
    void request_without_csrf_token_is_forbidden() throws Exception {
        mockMvc.perform(post("/api/v1/members")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"customer@test.com","password":"password123","name":"테스트","phone":"010-1234-5678","role":"CUSTOMER"}
                                """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"))
                .andExpect(jsonPath("$.error.details").value("CSRF 토큰이 없거나 올바르지 않습니다."));
    }
}

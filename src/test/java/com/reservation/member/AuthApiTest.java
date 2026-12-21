package com.reservation.member;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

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

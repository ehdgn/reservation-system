package com.reservation.member;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import com.reservation.ApiTestSupport;
import com.reservation.notice.FakeMailSender;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

class PasswordResetTest extends ApiTestSupport {

    private static final String EMAIL = "customer@test.com";
    private static final String NEW_PASSWORD = "brand-new-password";

    @Autowired FakeMailSender mail;

    @BeforeEach
    void setUp() {
        mail.reset();
    }

    @Test
    void the_link_changes_the_password_once_and_logs_out_every_device() throws Exception {
        Cookie phone = signUpAndLogin(EMAIL, Role.CUSTOMER);
        Cookie laptop = login(EMAIL, PASSWORD);
        Cookie someoneElse = signUpAndLogin("other@test.com", Role.CUSTOMER);
        String older = requestLink();
        String token = requestLink();
        assertThat(redisTemplate.keys("password-reset:*")).hasSize(2)
                .noneMatch(key -> key.contains(token)) // 저장소를 본 사람도 링크를 만들 수 없다
                .allSatisfy(key -> assertThat(redisTemplate.getExpire(key)).as("남은 시간(초)").isBetween(1700L, 1800L));

        complete(token, "short").andExpect(status().isBadRequest()); // 입력을 잘못해도 링크는 살아 있다
        complete(token, "가".repeat(25)).andExpect(jsonPath("$.error.code").value("INVALID_INPUT"));
        complete(token, NEW_PASSWORD).andExpect(status().isNoContent());

        me(phone, 401);
        me(laptop, 401);
        me(someoneElse, 200);
        loginStatus(PASSWORD, 401);
        loginStatus(NEW_PASSWORD, 200);
        complete(token, "another-password").andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("PASSWORD_RESET_INVALID"));
        complete(older, "another-password").andExpect(jsonPath("$.error.code").value("PASSWORD_RESET_INVALID")); // 그 전에 받은 링크도
        complete("made-up", "another-password").andExpect(jsonPath("$.error.code").value("PASSWORD_RESET_INVALID"));
        loginStatus(NEW_PASSWORD, 200);
    }

    @Test
    void using_one_link_twice_at_once_changes_the_password_once() throws Exception {
        signUp(EMAIL, Role.CUSTOMER);
        String token = requestLink();
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
            for (int i = 0; i < 8; i++) {
                String password = NEW_PASSWORD + i;
                results.add(pool.submit(() -> {
                    start.await();
                    return complete(token, password).andReturn().getResponse().getStatus();
                }));
            }
            start.countDown();
        }
        List<Integer> statuses = new ArrayList<>();
        for (Future<Integer> result : results) statuses.add(result.get());
        assertThat(statuses).filteredOn(s -> s == 204).hasSize(1);
        assertThat(statuses).filteredOn(s -> s == 400).hasSize(7);
    }

    @Test
    void an_unknown_email_looks_the_same_and_gets_no_mail() throws Exception {
        signUp(EMAIL, Role.CUSTOMER);
        signUp("trial@example.com", Role.CUSTOMER); // 받는 사람이 없는 예시 주소
        request("nobody@test.com", "1.1.1.1").andExpect(status().isAccepted());
        request("trial@example.com", "1.1.1.1").andExpect(status().isAccepted());
        requestLink(); // 뒤에 보낸 메일이 왔으니 앞의 요청도 처리됐다
        assertThat(mail.sent).allSatisfy(m -> assertThat(m.getTo()).containsExactly(EMAIL));

        mail.down = true;
        request(EMAIL, "1.1.1.1").andExpect(status().isAccepted()); // 메일 서버가 멈춘 것도 알려주지 않는다 (ERROR 로그로 남는다)
    }

    // 접속 주소를 바꿔도 한 사람의 메일함을 채울 수 없다. 가입 여부에 따라 달라지지도 않는다
    @Test
    void requests_are_limited_per_email_and_per_address() throws Exception {
        for (String email : List.of(EMAIL, "nobody@test.com")) {
            for (int i = 0; i < 3; i++) request(email, "10.0.0." + i).andExpect(status().isAccepted());
            request(email.toUpperCase(), "10.0.0.9").andExpect(status().isTooManyRequests());
        }
        redisTemplate.opsForValue().set("limit:reset-ip:9.9.9.9", "20", Duration.ofMinutes(1));
        request("new@test.com", "9.9.9.9").andExpect(status().isTooManyRequests());
    }

    // 여러 번 틀려 막힌 손님이 비밀번호 찾기로 온다. 바꾼 뒤에도 막혀 있으면 소용이 없다
    @Test
    void a_customer_who_was_blocked_can_log_in_after_the_reset() throws Exception {
        signUp(EMAIL, Role.CUSTOMER);
        for (int i = 0; i < 10; i++) loginStatus("wrong-" + i, 401);
        loginStatus(PASSWORD, 429);
        complete(requestLink(), NEW_PASSWORD).andExpect(status().isNoContent());
        loginStatus(NEW_PASSWORD, 200);
    }

    // 세션을 지우는 순간 처리 중이던 요청이 마지막 접속 시각만 다시 적은 상황. 그 브라우저의 모든 화면이 500이 되면 안 된다
    @Test
    void a_half_written_session_counts_as_logged_out() throws Exception {
        Cookie session = signUpAndLogin(EMAIL, Role.CUSTOMER);
        String key = "spring:session:sessions:" + new String(Base64.getDecoder().decode(session.getValue()), StandardCharsets.UTF_8);
        redisTemplate.opsForHash().delete(key, "creationTime");
        me(session, 401);
        mockMvc.perform(get("/login").cookie(session)).andExpect(status().isOk());
    }

    private String requestLink() throws Exception {
        int before = mail.sent.size();
        request(EMAIL, "1.1.1.1").andExpect(status().isAccepted());
        await().until(() -> mail.sent.size() > before);
        String text = mail.sent.getLast().getText();
        return text.substring(text.indexOf("/password-reset#") + 16).lines().findFirst().orElseThrow();
    }

    private ResultActions request(String email, String address) throws Exception {
        return mockMvc.perform(post("/api/v1/password-resets").with(csrf()).with(r -> {
            r.setRemoteAddr(address);
            return r;
        }).contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"" + email + "\"}"));
    }

    private ResultActions complete(String token, String password) throws Exception {
        return mockMvc.perform(post("/api/v1/password-resets/completion").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"%s\",\"password\":\"%s\"}".formatted(token, password)));
    }

    private void loginStatus(String password, int expected) throws Exception {
        mockMvc.perform(post("/api/v1/sessions").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(EMAIL, password))).andExpect(status().is(expected));
    }

    private void me(Cookie session, int expected) throws Exception {
        mockMvc.perform(get("/api/v1/members/me").cookie(session)).andExpect(status().is(expected));
    }
}

package com.reservation.member;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import com.reservation.ApiTestSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

// 비밀번호를 계속 넣어 보는 공격은 막고, 진짜 손님은 막지 않는다
class AttemptLimitTest extends ApiTestSupport {

    private static final String ATTACKER = "203.0.113.7";
    private static final String CUSTOMER = "198.51.100.20";

    @Test
    void guessing_is_stopped_without_locking_out_the_real_customer() throws Exception {
        signUp("victim@test.com", Role.CUSTOMER);
        signUp("neighbor@test.com", Role.CUSTOMER);
        for (int i = 0; i < 10; i++) assertThat(login(ATTACKER, "victim@test.com", "guess-" + i)).isEqualTo(401);

        assertThat(login(ATTACKER, "victim@test.com", PASSWORD)).as("맞는 비밀번호를 찾아도 들어가지 못한다").isEqualTo(429);
        assertThat(login(ATTACKER, "Victim@Test.com", PASSWORD)).as("DB는 대소문자를 구분하지 않으므로 같은 계정이다").isEqualTo(429);
        assertThat(login(CUSTOMER, "victim@test.com", PASSWORD)).as("다른 곳에서 접속한 진짜 손님").isEqualTo(200);
        assertThat(login(ATTACKER, "neighbor@test.com", PASSWORD)).as("같은 인터넷을 쓰는 다른 손님").isEqualTo(200);
        assertThat(redisTemplate.keys("limit:*")).isNotEmpty()
                .allSatisfy(key -> assertThat(redisTemplate.getExpire(key)).as("저절로 풀리는 시간(초)").isBetween(1L, 600L));
    }

    // DB에는 모두 victim@test.com으로 보인다. 받아 주면 글자를 바꿀 때마다 횟수가 새로 시작된다
    @ParameterizedTest
    @ValueSource(strings = {"víctim@test.com", "ｖictim@test.com", "victim\\u0001@test.com"})
    void lookalike_emails_do_not_get_more_tries(String lookalike) throws Exception {
        signUp("victim@test.com", Role.CUSTOMER);
        assertThat(login(ATTACKER, lookalike, PASSWORD)).isEqualTo(400);
        assertThat(signUpFrom(ATTACKER, lookalike)).isEqualTo(400);
        assertThat(send(ATTACKER, "/api/v1/password-resets", "{\"email\":\"%s\"}".formatted(lookalike))).isEqualTo(400);
    }

    // 비밀번호를 확인한 뒤에 세면, 한꺼번에 보낸 요청이 모두 "아직 0번"을 보고 지나간다
    @Test
    void sending_guesses_at_once_does_not_get_more_tries() throws Exception {
        signUp("victim@test.com", Role.CUSTOMER);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> guesses = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(40)) {
            for (int i = 0; i < 40; i++) {
                String guess = "guess-" + i;
                guesses.add(pool.submit(() -> {
                    start.await();
                    return login(ATTACKER, "victim@test.com", guess);
                }));
            }
            start.countDown();
        }
        List<Integer> results = new ArrayList<>();
        for (Future<Integer> guess : guesses) results.add(guess.get());
        assertThat(results).filteredOn(status -> status == 401).hasSize(10);
        assertThat(results).filteredOn(status -> status == 429).hasSize(30);
    }

    @Test
    void remembering_the_password_starts_the_count_over() throws Exception {
        signUp("customer@test.com", Role.CUSTOMER);
        for (int round = 0; round < 2; round++) {
            for (int i = 0; i < 9; i++) assertThat(login(CUSTOMER, "customer@test.com", "wrong-" + i)).isEqualTo(401);
            assertThat(login(CUSTOMER, "customer@test.com", PASSWORD)).isEqualTo(200);
        }
    }

    // 이메일을 바꿔 가며 시도하거나, 비밀번호 확인(일부러 느린 작업)을 계속 시켜 서버를 지치게 하는 경우
    @Test
    void one_address_has_a_total_limit() throws Exception {
        signUp("customer@test.com", Role.CUSTOMER);
        redisTemplate.opsForValue().set("limit:login-ip:" + ATTACKER, "99", Duration.ofMinutes(1));
        assertThat(login(ATTACKER, "customer@test.com", PASSWORD)).as("100번째").isEqualTo(200);
        assertThat(login(ATTACKER, "customer@test.com", PASSWORD)).as("맞는 비밀번호로 계속해도 센다").isEqualTo(429);

        redisTemplate.opsForValue().set("limit:sign-up-ip:" + ATTACKER, "29", Duration.ofMinutes(1));
        assertThat(signUpFrom(ATTACKER, "a@test.com")).as("30번째").isEqualTo(201);
        assertThat(signUpFrom(ATTACKER, "b@test.com")).isEqualTo(429);
        assertThat(signUpFrom(CUSTOMER, "b@test.com")).isEqualTo(201);
    }

    private int login(String ip, String email, String password) throws Exception {
        return send(ip, "/api/v1/sessions", """
                {"email":"%s","password":"%s"}
                """.formatted(email, password));
    }

    private int signUpFrom(String ip, String email) throws Exception {
        return send(ip, "/api/v1/members", """
                {"email":"%s","password":"%s","name":"테스트","phone":"010-1234-5678","role":"CUSTOMER"}
                """.formatted(email, PASSWORD));
    }

    private int send(String ip, String path, String json) throws Exception {
        return mockMvc.perform(post(path).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json).with(request -> {
            request.setRemoteAddr(ip);
            return request;
        })).andReturn().getResponse().getStatus();
    }
}

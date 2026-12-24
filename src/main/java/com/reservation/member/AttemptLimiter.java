package com.reservation.member;

import java.time.Duration;
import java.util.List;
import java.util.Locale;

import com.reservation.global.error.BusinessException;
import com.reservation.global.error.ErrorCode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

// 로그인과 가입 횟수 제한. 비밀번호 확인(BCrypt)보다 먼저 센다: 나중에 세면 한꺼번에 보낸 요청이 모두 통과하고, 느린 확인으로 CPU도 지친다.
// 계정을 잠그지 않고 "계정 + 접속 주소"로 센다. 계정만으로 세면 남이 일부러 틀려 진짜 손님을 못 들어오게 할 수 있다.
//
// 접속 주소는 getRemoteAddr()라서 프록시 뒤에 배포하면 server.forward-headers-strategy를 켜야 한다. 안 켜면 모든 손님이 한 주소로 세어진다
// shortcut: 공격자가 주소를 아주 많이 가지면 막지 못한다. 실제로 겪으면 CAPTCHA나 앞단 방화벽을 쓴다
@Component
public class AttemptLimiter {

    // 오류 문구의 "10분"과 같아야 한다
    private static final Duration WINDOW = Duration.ofMinutes(10);
    // 세기와 만료 설정을 한 번에 한다. 나누면 그 사이 서버가 꺼졌을 때 영영 풀리지 않는 기록이 남는다
    private static final RedisScript<Long> HIT = RedisScript.of("""
            local count = redis.call('INCR', KEYS[1])
            if count == 1 then redis.call('EXPIRE', KEYS[1], ARGV[1]) end
            return count
            """, Long.class);

    private final StringRedisTemplate redis;
    private final int loginPerAccount;
    private final int loginPerIp;
    private final int signUpPerIp;
    private final int resetPerEmail;
    private final int resetPerIp;

    public AttemptLimiter(StringRedisTemplate redis,
                          @Value("${limit.login-per-account}") int loginPerAccount,
                          @Value("${limit.login-per-ip}") int loginPerIp,
                          @Value("${limit.sign-up-per-ip}") int signUpPerIp,
                          @Value("${limit.reset-per-email}") int resetPerEmail,
                          @Value("${limit.reset-per-ip}") int resetPerIp) {
        this.redis = redis;
        this.loginPerAccount = loginPerAccount;
        this.loginPerIp = loginPerIp;
        this.signUpPerIp = signUpPerIp;
        this.resetPerEmail = resetPerEmail;
        this.resetPerIp = resetPerIp;
    }

    public void beforeLogin(String email, String ip) {
        hit("limit:login-ip:" + ip, loginPerIp);
        hit(accountKey(email, ip), loginPerAccount);
    }

    // 접속 주소의 횟수는 지우지 않는다. 지우면 자기 계정으로 계속 로그인해 서버를 지치게 할 수 있다
    public void loginSucceeded(String email, String ip) {
        redis.delete(accountKey(email, ip));
    }

    public void beforeSignUp(String ip) {
        hit("limit:sign-up-ip:" + ip, signUpPerIp);
    }

    // 남의 메일함을 메일로 채우지 못하게, 접속 주소와 상관없이 이메일마다 센다. 가입하지 않은 이메일도 똑같이 센다.
    // 남이 일부러 횟수를 다 써도 앞서 보낸 링크는 그대로 쓸 수 있어 진짜 손님이 막히지 않는다
    public void beforePasswordReset(String email, String ip) {
        hit("limit:reset-ip:" + ip, resetPerIp);
        hit("limit:reset:" + email.toLowerCase(Locale.ROOT), resetPerEmail);
    }

    private void hit(String key, int limit) {
        if (redis.execute(HIT, List.of(key), String.valueOf(WINDOW.toSeconds())) > limit) {
            throw new BusinessException(ErrorCode.TOO_MANY_ATTEMPTS, key);
        }
    }

    // DB는 이메일의 대소문자를 구분하지 않는다. 그대로 쓰면 글자만 바꿔 횟수를 늘릴 수 있다
    private static String accountKey(String email, String ip) {
        return "limit:login:" + ip + ":" + email.toLowerCase(Locale.ROOT);
    }
}

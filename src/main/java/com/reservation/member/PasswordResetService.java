package com.reservation.member;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;

import com.reservation.global.error.BusinessException;
import com.reservation.global.error.ErrorCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.task.TaskExecutor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.mail.MailSender;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

// 비밀번호 찾기. 메일로 받은 링크를 연 사람만 새 비밀번호를 정할 수 있다
@Slf4j
@Service
public class PasswordResetService {

    // 메일 문구의 "30분"과 같아야 한다
    private static final Duration LINK_TTL = Duration.ofMinutes(30);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final MemberRepository memberRepository;
    private final MemberService memberService;
    private final LoginSessions loginSessions;
    private final StringRedisTemplate redis;
    private final MailSender mailSender;
    private final TaskExecutor executor;
    private final TransactionTemplate transaction;
    private final String from;
    private final String baseUrl;

    public PasswordResetService(MemberRepository memberRepository, MemberService memberService, LoginSessions loginSessions,
                                StringRedisTemplate redis, MailSender mailSender,
                                @Qualifier("applicationTaskExecutor") TaskExecutor executor, TransactionTemplate transaction,
                                @Value("${notice.from}") String from, @Value("${app.base-url}") String baseUrl) {
        this.memberRepository = memberRepository;
        this.memberService = memberService;
        this.loginSessions = loginSessions;
        this.redis = redis;
        this.mailSender = mailSender;
        this.executor = executor;
        this.transaction = transaction;
        this.from = from;
        this.baseUrl = baseUrl;
    }

    // 회원을 찾는 것부터 뒤에서 한다. 가입한 이메일일 때만 응답이 느리면 그 시간으로 가입했는지 알아낼 수 있다.
    // shortcut: 보내기 직전에 서버가 꺼지면 메일이 가지 않는다. 손님이 다시 누르면 되므로 알림 메일처럼 DB에 적어 두지 않는다
    public void request(String email) {
        executor.execute(() -> {
            try {
                memberRepository.findByEmail(email).filter(Member::hasMailbox).ifPresent(this::sendLink);
            } catch (RuntimeException e) {
                log.error("비밀번호 찾기 메일 보내기 실패", e);
            }
        });
    }

    private void sendLink(Member member) {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        // 링크의 값은 해시로만 저장한다. 저장소가 새어 나가도 링크를 만들 수 없다.
        // 지금 비밀번호의 지문도 함께 적어, 비밀번호가 바뀌면 그 전에 보낸 링크가 모두 못 쓰게 된다
        redis.opsForValue().set(key(token), member.getId() + ":" + sha256(member.getPasswordHash()), LINK_TTL);

        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(member.getEmail());
        message.setSubject("식당 예약 비밀번호 바꾸기");
        // # 뒤는 브라우저가 서버로 보내지 않아 접속 기록에 남지 않는다
        message.setText("""
                %s님, 아래 주소를 열어 새 비밀번호를 정해 주세요.

                %s/password-reset#%s

                30분 동안 한 번만 쓸 수 있습니다.
                직접 요청하지 않았다면 이 메일을 무시하세요. 비밀번호는 바뀌지 않습니다.
                """.formatted(member.getName(), baseUrl, token));
        mailSender.send(message);
    }

    // 바꾼 회원의 이메일을 돌려준다
    public String complete(String token, String newPassword) {
        String saved = redis.opsForValue().get(key(token));
        if (saved == null) throw new BusinessException(ErrorCode.PASSWORD_RESET_INVALID, "없거나 만료된 링크");
        String[] parts = saved.split(":");

        String email = transaction.execute(tx -> {
            // 회원 행을 잠근 뒤 확인한다. 같은 링크를 동시에 두 번 써도 먼저 온 쪽만 바꾼다
            Member member = memberRepository.findByIdForUpdate(Long.valueOf(parts[0]))
                    .filter(m -> sha256(m.getPasswordHash()).equals(parts[1]))
                    .orElseThrow(() -> new BusinessException(ErrorCode.PASSWORD_RESET_INVALID, "이미 쓴 링크"));
            member.changePassword(memberService.encode(newPassword));
            return member.getEmail();
        });
        // 커밋한 뒤에 지운다. 먼저 지우면 그 사이 옛 비밀번호로 다시 로그인할 수 있다
        loginSessions.endAll(email);
        return email;
    }

    private static String key(String token) {
        return "password-reset:" + sha256(token);
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // 모든 자바에 들어 있다
        }
    }
}

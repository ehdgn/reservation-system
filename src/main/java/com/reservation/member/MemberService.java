package com.reservation.member;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Optional;

import com.reservation.global.error.BusinessException;
import com.reservation.global.error.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class MemberService {

    private static final int BCRYPT_MAX_BYTES = 72; // 넘으면 PasswordEncoder가 예외를 던져 500이 된다

    private final MemberRepository memberRepository;
    private final PasswordEncoder passwordEncoder;
    private final Clock clock;

    // 지금 예약이 막혀 있으면 풀리는 시각. 세션에 담아 두면 로그인 뒤에 걸린 제한을 놓치므로 DB에서 읽는다
    @Transactional(readOnly = true)
    public Optional<LocalDateTime> activeRestriction(Long memberId) {
        LocalDateTime now = LocalDateTime.now(clock);
        return memberRepository.findById(memberId).filter(m -> m.isRestricted(now)).map(Member::getRestrictedUntil);
    }

    // 내 계정 화면에만 보여준다. 세션과 MemberResponse에는 전화번호를 담지 않으므로 DB에서 읽는다
    @Transactional(readOnly = true)
    public String phone(Long memberId) {
        return memberRepository.findById(memberId).map(Member::getPhone)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "회원 " + memberId));
    }

    // 가입과 비밀번호 찾기가 함께 쓴다
    String encode(String password) {
        if (password.getBytes(StandardCharsets.UTF_8).length > BCRYPT_MAX_BYTES) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "비밀번호가 너무 깁니다. 한글은 24자까지 쓸 수 있습니다");
        }
        return passwordEncoder.encode(password);
    }

    @Transactional
    public MemberResponse signUp(SignUpRequest request) {
        // 역할을 요청에서 받으므로, 막지 않으면 누구나 운영자로 가입할 수 있다
        if (request.role() == Role.ADMIN) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "가입할 수 없는 역할입니다");
        }
        if (memberRepository.existsByEmail(request.email())) {
            throw new BusinessException(ErrorCode.EMAIL_DUPLICATED, request.email());
        }
        Member member = new Member(request.email(), encode(request.password()),
                request.name(), request.phone(), request.role());
        try {
            return MemberResponse.from(memberRepository.saveAndFlush(member));
        } catch (DataIntegrityViolationException e) {
            // 위 확인과 저장 사이에 같은 이메일로 동시에 가입한 경우. 최종 방어선은 DB의 UNIQUE 제약
            throw new BusinessException(ErrorCode.EMAIL_DUPLICATED, request.email());
        }
    }
}

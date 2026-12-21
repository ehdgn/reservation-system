package com.reservation.member;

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

    private final MemberRepository memberRepository;
    private final PasswordEncoder passwordEncoder;

    @Transactional
    public MemberResponse signUp(SignUpRequest request) {
        if (memberRepository.existsByEmail(request.email())) {
            throw new BusinessException(ErrorCode.EMAIL_DUPLICATED, request.email());
        }
        Member member = new Member(request.email(), passwordEncoder.encode(request.password()),
                request.name(), request.phone(), request.role());
        try {
            return MemberResponse.from(memberRepository.saveAndFlush(member));
        } catch (DataIntegrityViolationException e) {
            // 위 확인과 저장 사이에 같은 이메일로 동시에 가입한 경우. 최종 방어선은 DB의 UNIQUE 제약
            throw new BusinessException(ErrorCode.EMAIL_DUPLICATED, request.email());
        }
    }
}

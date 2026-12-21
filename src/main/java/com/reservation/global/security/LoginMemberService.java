package com.reservation.global.security;

import com.reservation.member.MemberRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// 로그인할 때 Spring Security가 이메일로 회원을 찾기 위해 부른다
@Service
@RequiredArgsConstructor
public class LoginMemberService implements UserDetailsService {

    private final MemberRepository memberRepository;

    @Override
    @Transactional(readOnly = true)
    public UserDetails loadUserByUsername(String email) {
        // 없는 이메일이어도 Spring Security가 "비밀번호 틀림"과 같은 오류로 바꿔준다 → 가입된 이메일인지 알려주지 않음
        return memberRepository.findByEmail(email)
                .map(LoginMember::from)
                .orElseThrow(() -> new UsernameNotFoundException("회원 없음"));
    }
}

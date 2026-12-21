package com.reservation.global.security;

import java.util.Collection;
import java.util.List;

import com.reservation.member.Member;
import com.reservation.member.Role;
import lombok.Getter;
import org.springframework.security.core.CredentialsContainer;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

// 로그인한 회원 정보. 세션(Redis)에 저장되므로 엔티티가 아닌 필요한 값만 담는다.
// CredentialsContainer: 인증이 끝나면 Spring Security가 eraseCredentials()를 불러 비밀번호 해시를 지운다 → 세션에 해시가 남지 않음
@Getter
public class LoginMember implements UserDetails, CredentialsContainer {

    private final Long id;
    private final String email;
    private final String name;
    private final Role role;
    private String passwordHash;

    private LoginMember(Long id, String email, String name, Role role, String passwordHash) {
        this.id = id;
        this.email = email;
        this.name = name;
        this.role = role;
        this.passwordHash = passwordHash;
    }

    public static LoginMember from(Member member) {
        return new LoginMember(member.getId(), member.getEmail(), member.getName(), member.getRole(), member.getPasswordHash());
    }

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return List.of(new SimpleGrantedAuthority("ROLE_" + role.name()));
    }

    @Override
    public String getPassword() {
        return passwordHash;
    }

    @Override
    public String getUsername() {
        return email;
    }

    @Override
    public void eraseCredentials() {
        this.passwordHash = null;
    }
}

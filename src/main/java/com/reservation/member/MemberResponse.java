package com.reservation.member;

import com.reservation.global.security.LoginMember;

// 응답에는 비밀번호 해시, 전화번호처럼 필요 없는 값을 넣지 않는다
public record MemberResponse(Long id, String email, String name, Role role) {

    public static MemberResponse from(Member member) {
        return new MemberResponse(member.getId(), member.getEmail(), member.getName(), member.getRole());
    }

    public static MemberResponse from(LoginMember member) {
        return new MemberResponse(member.getId(), member.getEmail(), member.getName(), member.getRole());
    }
}

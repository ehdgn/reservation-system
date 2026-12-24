package com.reservation.member;

import com.reservation.global.security.LoginMember;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/members")
@RequiredArgsConstructor
public class MemberController {

    private final MemberService memberService;
    private final AttemptLimiter attemptLimiter;

    // 회원가입. 회원 단건 조회 API가 없어 Location 헤더 대신 본문으로 결과를 돌려준다
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public MemberResponse signUp(@Valid @RequestBody SignUpRequest request, HttpServletRequest httpRequest) {
        attemptLimiter.beforeSignUp(httpRequest.getRemoteAddr());
        return memberService.signUp(request);
    }

    // 내 정보. 세션에 저장된 로그인 정보를 그대로 쓴다 (DB 조회 없음)
    @GetMapping("/me")
    public MemberResponse me(@AuthenticationPrincipal LoginMember loginMember) {
        return MemberResponse.from(loginMember);
    }
}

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
    private final WithdrawalService withdrawalService;
    private final LoginSessions loginSessions;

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

    // DELETE는 본문을 버리는 프록시가 있어 비밀번호를 안전하게 받을 수 없다. 주소에 넣으면 기록에 남는다
    @PostMapping("/me/withdrawal")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void withdraw(@AuthenticationPrincipal LoginMember loginMember, @Valid @RequestBody WithdrawRequest request,
                         HttpServletRequest httpRequest) {
        // 로그인된 화면에서 비밀번호를 계속 넣어 보는 것도 로그인과 똑같이 센다
        attemptLimiter.beforeLogin(loginMember.getEmail(), httpRequest.getRemoteAddr());
        withdrawalService.withdraw(loginMember.getId(), request.password());
        loginSessions.endAll(loginMember.getEmail());
    }
}

package com.reservation.member;

import com.reservation.global.security.LoginMember;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

// 로그인 = 세션 만들기, 로그아웃 = 세션 지우기로 보고 /sessions 자원으로 표현했다 (REST)
@RestController
@RequestMapping("/api/v1/sessions")
@RequiredArgsConstructor
public class SessionController {

    private final AuthenticationManager authenticationManager;
    private final AttemptLimiter attemptLimiter;
    private final SecurityContextRepository securityContextRepository;
    private final SecurityContextHolderStrategy contextHolderStrategy = SecurityContextHolder.getContextHolderStrategy();

    @PostMapping
    public MemberResponse login(@Valid @RequestBody LoginRequest request,
                                HttpServletRequest httpRequest, HttpServletResponse httpResponse) {
        attemptLimiter.beforeLogin(request.email(), httpRequest.getRemoteAddr());
        // 비밀번호가 틀리면 AuthenticationException → GlobalExceptionHandler가 401 LOGIN_FAILED
        Authentication authentication = authenticationManager.authenticate(
                UsernamePasswordAuthenticationToken.unauthenticated(request.email(), request.password()));
        attemptLimiter.loginSucceeded(request.email(), httpRequest.getRemoteAddr());

        // 로그인 전에 쓰던 세션은 버리고 새로 만든다 (세션 고정 공격 방지: 미리 알아낸 세션 ID로 로그인 상태를 가로채는 것).
        // changeSessionId()는 Redis 키 이름을 바꾸는데, 같은 세션으로 로그인이 동시에 오면 나중 요청은 바꿀 키가 없어 500이 난다.
        // 삭제는 여러 번 해도 결과가 같아서 안전하다. 새 세션은 아래 saveContext가 만든다
        HttpSession oldSession = httpRequest.getSession(false);
        if (oldSession != null) {
            oldSession.invalidate();
        }

        SecurityContext context = contextHolderStrategy.createEmptyContext();
        context.setAuthentication(authentication);
        contextHolderStrategy.setContext(context);
        securityContextRepository.saveContext(context, httpRequest, httpResponse);

        return MemberResponse.from((LoginMember) authentication.getPrincipal());
    }

    @DeleteMapping("/current")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(HttpServletRequest httpRequest, HttpServletResponse httpResponse, Authentication authentication) {
        new SecurityContextLogoutHandler().logout(httpRequest, httpResponse, authentication);
    }
}

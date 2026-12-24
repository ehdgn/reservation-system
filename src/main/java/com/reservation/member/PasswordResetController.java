package com.reservation.member;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/password-resets")
@RequiredArgsConstructor
public class PasswordResetController {

    private final PasswordResetService passwordResetService;
    private final AttemptLimiter attemptLimiter;

    // 가입하지 않은 이메일이어도 똑같이 202. 다르게 답하면 누가 가입했는지 알아낼 수 있다
    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void request(@Valid @RequestBody PasswordResetRequest request, HttpServletRequest httpRequest) {
        attemptLimiter.beforePasswordReset(request.email(), httpRequest.getRemoteAddr());
        passwordResetService.request(request.email());
    }

    @PostMapping("/completion")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void complete(@Valid @RequestBody CompletePasswordResetRequest request, HttpServletRequest httpRequest) {
        String email = passwordResetService.complete(request.token(), request.password());
        // 비밀번호를 여러 번 틀려서 온 손님이 많다. 새 비밀번호로 바로 로그인할 수 있게 한다
        attemptLimiter.loginSucceeded(email, httpRequest.getRemoteAddr());
    }
}

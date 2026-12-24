package com.reservation.member;

import lombok.RequiredArgsConstructor;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.stereotype.Component;

// 한 회원의 모든 로그인. 세션에는 로그인할 때의 정보가 담겨 있어, 비밀번호를 바꾸거나 탈퇴해도 지우지 않으면 계속 쓸 수 있다
@Component
@RequiredArgsConstructor
public class LoginSessions {

    private final FindByIndexNameSessionRepository<? extends Session> sessions;

    public void endAll(String email) {
        sessions.findByPrincipalName(email).keySet().forEach(sessions::deleteById);
    }
}

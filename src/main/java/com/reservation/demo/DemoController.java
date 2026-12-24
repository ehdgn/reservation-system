package com.reservation.demo;

import com.reservation.global.security.LoginMember;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

// 사장님만 (SecurityConfig). DEMO_DATA가 꺼져 있으면 이 주소는 없다 (404)
@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name = "demo.data", havingValue = "true")
public class DemoController {

    private final DemoData demoData;

    @PostMapping("/api/v1/demo/store")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void giveStore(@AuthenticationPrincipal LoginMember loginMember) {
        demoData.giveStore(loginMember.getId());
    }
}

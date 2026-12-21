package com.reservation;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

// 앱의 Clock 빈 대신 테스트 시계를 주입한다 (@Primary). 생성·수정 시각(JPA Auditing)도 같은 시계를 쓴다
@TestConfiguration(proxyBeanMethods = false)
public class TestClockConfiguration {

    @Bean
    @Primary
    public MutableClock mutableClock() {
        return new MutableClock();
    }
}

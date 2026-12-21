package com.reservation;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

// 테스트용 시계. setNow()로 앱의 "지금"을 원하는 시각에 고정하고, reset()하면 실제 시각으로 돌아간다.
// 앱이 LocalDateTime.now()가 아니라 주입된 Clock만 쓰기 때문에 가능하다 (1주차 TimeConfig)
public class MutableClock extends Clock {

    private static final ZoneId ZONE = ZoneId.of("Asia/Seoul");

    private volatile Instant fixed; // null이면 실제 시각

    public void setNow(LocalDateTime now) {
        this.fixed = now.atZone(ZONE).toInstant();
    }

    public void reset() {
        this.fixed = null;
    }

    @Override
    public ZoneId getZone() {
        return ZONE;
    }

    @Override
    public Clock withZone(ZoneId zone) {
        throw new UnsupportedOperationException("테스트 시계는 Asia/Seoul 고정");
    }

    @Override
    public Instant instant() {
        Instant now = fixed;
        return now != null ? now : Instant.now();
    }
}

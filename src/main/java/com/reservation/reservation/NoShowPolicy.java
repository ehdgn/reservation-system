package com.reservation.reservation;

import java.time.LocalDate;
import java.time.LocalDateTime;

// 노쇼 패널티 규칙 (PLAN.md 4장): 최근 90일 노쇼 2회 → 30일 예약 제한.
// "최근"은 사장님이 버튼을 누른 날이 아니라 방문하기로 한 날이 기준이다. 늦게 처리해도 손님에게 불리해지지 않는다
final class NoShowPolicy {

    private static final int WINDOW_DAYS = 90;
    private static final int LIMIT = 2;
    private static final int RESTRICTION_DAYS = 30;

    private NoShowPolicy() {
    }

    static LocalDate countedFrom(LocalDateTime now) {
        return now.toLocalDate().minusDays(WINDOW_DAYS);
    }

    static boolean isRestricted(long recentNoShows) {
        return recentNoShows >= LIMIT;
    }

    static LocalDateTime restrictedUntil(LocalDateTime now) {
        return now.plusDays(RESTRICTION_DAYS);
    }
}

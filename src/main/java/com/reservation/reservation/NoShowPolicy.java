package com.reservation.reservation;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;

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

    // 노쇼 하나를 취소한 뒤 남은 기록으로 제한을 다시 계산한다. 무조건 풀면 다른 노쇼로 받은 벌까지 사라진다.
    // 노쇼로 처리한 순간마다 그때까지의 횟수를 다시 세어, 제한이 걸렸을 가장 늦은 시점을 찾는다. 없으면 null
    static LocalDateTime restrictedUntil(List<ReservationRepository.NoShow> noShows) {
        return noShows.stream()
                .filter(marked -> {
                    LocalDate from = countedFrom(marked.getMarkedAt());
                    return !marked.getVisitDate().isBefore(from) && isRestricted(noShows.stream()
                            .filter(n -> !n.getVisitDate().isBefore(from) && !n.getMarkedAt().isAfter(marked.getMarkedAt()))
                            .count());
                })
                .map(marked -> restrictedUntil(marked.getMarkedAt()))
                .max(Comparator.naturalOrder())
                .orElse(null);
    }
}

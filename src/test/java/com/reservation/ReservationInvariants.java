package com.reservation;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;

// PLAN.md 4장의 불변식. 모든 동시성 테스트 끝에 붙인다. 결과가 0행이어야 통과.
// 코드가 아니라 DB에 실제로 남은 데이터를 직접 확인한다 (성공 횟수만 세면 놓치는 문제를 잡기 위해)
public final class ReservationInvariants {

    // 유효 예약 = CONFIRMED 또는 만료 전 HOLD (앱 쿼리와 같은 정의)
    private static final String ACTIVE = "(r.status = 'CONFIRMED' OR (r.status = 'HOLD' AND r.hold_expires_at > ?))";

    // 불변식 1·3: 유효 예약 인원 합계 <= 정원
    private static final String OVERBOOKED_SLOTS = """
            SELECT s.id, s.capacity, SUM(r.party_size) AS used
            FROM time_slots s JOIN reservations r ON r.time_slot_id = s.id
            WHERE %s
            GROUP BY s.id, s.capacity
            HAVING SUM(r.party_size) > s.capacity
            """.formatted(ACTIVE);

    // 불변식 2: 같은 회원·같은 슬롯의 유효 예약 <= 1건
    private static final String DUPLICATE_ACTIVE = """
            SELECT r.member_id, r.time_slot_id, COUNT(*) AS cnt
            FROM reservations r
            WHERE %s
            GROUP BY r.member_id, r.time_slot_id
            HAVING COUNT(*) > 1
            """.formatted(ACTIVE);

    private ReservationInvariants() {
    }

    public static List<Map<String, Object>> overbookedSlots(JdbcTemplate jdbc, LocalDateTime now) {
        return jdbc.queryForList(OVERBOOKED_SLOTS, now);
    }

    public static List<Map<String, Object>> duplicateActiveReservations(JdbcTemplate jdbc, LocalDateTime now) {
        return jdbc.queryForList(DUPLICATE_ACTIVE, now);
    }

    public static void assertHold(JdbcTemplate jdbc, LocalDateTime now) {
        assertThat(overbookedSlots(jdbc, now)).as("불변식 위반: 초과 예약된 슬롯").isEmpty();
        assertThat(duplicateActiveReservations(jdbc, now)).as("불변식 위반: 같은 회원의 중복 유효 예약").isEmpty();
    }
}

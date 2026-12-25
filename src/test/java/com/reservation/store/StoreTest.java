package com.reservation.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;

import com.reservation.member.Member;
import com.reservation.member.Role;
import org.junit.jupiter.api.Test;

// DB 없이 도는 순수 로직 테스트. 반복문 경계(마지막 슬롯이 들어가나)를 확인한다
class StoreTest {

    @Test
    void slots_start_every_interval_and_end_before_closing() {
        Store store = store(LocalTime.of(11, 0), LocalTime.of(22, 0), 60);

        assertThat(store.slotStartTimes())
                .hasSize(11)
                .startsWith(LocalTime.of(11, 0))
                .endsWith(LocalTime.of(21, 0)); // 21:00~22:00이 마지막. 22:00 시작은 영업 종료라 없음
    }

    @Test
    void slot_that_would_end_after_closing_is_not_created() {
        // 13:00 시작 슬롯은 14:00에 끝나 영업 종료(13:30)를 넘으므로 빠진다
        Store store = store(LocalTime.of(11, 0), LocalTime.of(13, 30), 60);

        assertThat(store.slotStartTimes()).containsExactly(LocalTime.of(11, 0), LocalTime.of(12, 0));
    }

    // 60분마다 받지만 90분 머문다: 21:00에 앉으면 22:30이라 마지막은 20:00
    @Test
    void last_guest_leaves_before_closing() {
        Store store = Store.builder()
                .owner(new Member("owner@test.com", "hash", "사장님", "010-0000-0000", Role.OWNER))
                .name("식당").openTime(LocalTime.of(11, 0)).closeTime(LocalTime.of(22, 0))
                .slotIntervalMinutes(60).stayMinutes(90)
                .defaultCapacity(20).maxPartySize(6).bookingOpenDay(1).bookingOpenTime(LocalTime.of(10, 0))
                .build();

        assertThat(store.slotStartTimes()).endsWith(LocalTime.of(20, 0));
    }

    @Test
    void late_closing_store_does_not_wrap_past_midnight() {
        // LocalTime에 분을 더하는 방식이면 23:30 + 60분 = 00:30으로 되돌아가 반복이 끝나지 않을 수 있는 경우
        Store store = store(LocalTime.of(22, 30), LocalTime.of(23, 59), 60);

        assertThat(store.slotStartTimes()).containsExactly(LocalTime.of(22, 30));
    }

    @Test
    void a_whole_month_opens_together_in_the_month_before() {
        Store store = store(LocalTime.of(11, 0), LocalTime.of(22, 0), 60); // 매달 22일 10:00 오픈

        for (String day : List.of("2027-03-01", "2027-03-31")) { // 2월에는 31일이 없다
            assertThat(store.bookingOpensAt(LocalDate.parse(day))).isEqualTo("2027-02-22T10:00:00");
        }
        assertThat(store.bookingOpensAt(LocalDate.of(2027, 1, 1))).as("해가 바뀌어도").isEqualTo("2026-12-22T10:00:00");
    }

    @Test
    void next_opening_moves_to_the_next_month_once_this_month_has_opened() {
        Store store = store(LocalTime.of(11, 0), LocalTime.of(22, 0), 60);

        assertThat(store.nextBookingOpening(LocalDateTime.parse("2027-01-22T10:00:00"))).isEqualTo("2027-01-22T10:00:00");
        assertThat(store.nextBookingOpening(LocalDateTime.parse("2027-01-22T10:00:01"))).isEqualTo("2027-02-22T10:00:00");
        assertThat(store.nextBookingOpening(LocalDateTime.parse("2027-01-31T12:00:00"))).isEqualTo("2027-02-22T10:00:00");
    }

    @Test
    void opening_must_be_before_closing() {
        assertThatThrownBy(() -> store(LocalTime.of(22, 0), LocalTime.of(11, 0), 60))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private Store store(LocalTime open, LocalTime close, int intervalMinutes) {
        return Store.builder()
                .owner(new Member("owner@test.com", "hash", "사장님", "010-0000-0000", Role.OWNER))
                .name("식당").address("서울").phone("02-000-0000")
                .openTime(open).closeTime(close)
                .slotIntervalMinutes(intervalMinutes)
                .defaultCapacity(20).maxPartySize(6).depositPerPerson(5000)
                .bookingOpenDay(22).bookingOpenTime(LocalTime.of(10, 0))
                .build();
    }
}

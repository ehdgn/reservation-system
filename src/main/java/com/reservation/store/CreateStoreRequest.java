package com.reservation.store;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.util.Set;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

// 형식 검증만. "시작 < 종료"처럼 두 값을 비교하는 규칙은 서비스에서 확인한다
public record CreateStoreRequest(
        @NotBlank @Size(max = 100) String name,
        @NotBlank @Size(max = 255) String address,
        @NotBlank @Size(max = 20) String phone,
        @NotNull LocalTime openTime,
        @NotNull LocalTime closeTime,
        @Min(10) @Max(240) int slotIntervalMinutes,
        // 보내지 않으면 예약 간격과 같다
        @Min(10) @Max(360) Integer stayMinutes,
        @Positive @Max(500) int defaultCapacity,
        @Positive @Max(20) int maxPartySize,
        // 0원이면 결제할 것이 없어 예약이 확정되지 못한다. 예약금은 노쇼 방지의 핵심이라 최소 금액을 둔다
        @Min(1_000) @Max(1_000_000) int depositPerPerson,
        // 매달 이 날 다음 달 예약을 모두 연다
        @Min(1) @Max(Store.MAX_BOOKING_OPEN_DAY) int bookingOpenDay,
        @NotNull LocalTime bookingOpenTime,
        // 보내지 않으면 쉬는 날 없음
        @Size(max = 6) Set<@NotNull DayOfWeek> closedDays
) {
}

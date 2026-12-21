package com.reservation.slot;

import java.time.LocalDate;
import java.time.LocalTime;

// remaining = 정원 - 유효 예약 인원. 저장하지 않고 조회할 때 계산한다 (정규화)
public record SlotResponse(Long id, LocalDate slotDate, LocalTime startTime, int capacity, int remaining) {
}

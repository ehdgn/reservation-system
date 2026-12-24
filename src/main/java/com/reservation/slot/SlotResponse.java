package com.reservation.slot;

import java.time.LocalDate;
import java.time.LocalTime;

// remaining = 지금 예약하면 앉을 수 있는 인원. 이용 시간이 겹치는 앞뒤 예약까지 센다 (SlotService.remaining). 저장하지 않고 조회할 때 계산한다 (정규화)
public record SlotResponse(Long id, LocalDate slotDate, LocalTime startTime, LocalTime endTime, int capacity, int remaining) {
}

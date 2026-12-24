package com.reservation.reservation;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;

import com.reservation.member.Role;
import com.reservation.slot.TimeSlot;

// status는 "지금 기준 실제 상태". 만료 시각이 지난 HOLD는 스케줄러가 치우기 전이어도 EXPIRED로 보여준다
public record ReservationResponse(
        Long id,
        Long storeId,
        String storeName,
        Long slotId,
        LocalDate slotDate,
        LocalTime startTime,
        LocalTime endTime,
        int partySize,
        ReservationStatus status,
        Role canceledBy,
        int depositAmount,
        LocalDateTime holdExpiresAt
) {

    public static ReservationResponse from(Reservation reservation, LocalDateTime now) {
        TimeSlot slot = reservation.getTimeSlot();
        return new ReservationResponse(reservation.getId(), slot.getStore().getId(), slot.getStore().getName(),
                slot.getId(), slot.getSlotDate(), slot.getStartTime(), slot.endTime(), reservation.getPartySize(),
                reservation.effectiveStatus(now), reservation.getCanceledBy(), reservation.getDepositAmount(), reservation.getHoldExpiresAt());
    }
}

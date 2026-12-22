package com.reservation.reservation;

import java.time.LocalDateTime;
import java.time.LocalTime;

import com.reservation.member.Role;

// 사장님용 예약 현황. 손님에게 연락할 수 있도록 이름·전화번호를 포함한다 (해당 가게 사장님만 볼 수 있음)
public record StoreReservationResponse(
        Long id,
        Long slotId,
        LocalTime startTime,
        int partySize,
        ReservationStatus status,
        Role canceledBy,
        String customerName,
        String customerPhone
) {

    public static StoreReservationResponse from(Reservation reservation, LocalDateTime now) {
        return new StoreReservationResponse(reservation.getId(), reservation.getTimeSlot().getId(),
                reservation.getTimeSlot().getStartTime(), reservation.getPartySize(), reservation.effectiveStatus(now), reservation.getCanceledBy(),
                reservation.getMember().getName(), reservation.getMember().getPhone());
    }
}

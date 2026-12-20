package com.reservation.reservation;

import java.time.LocalDateTime;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ReservationRepository extends JpaRepository<Reservation, Long> {

    // 유효 예약 = CONFIRMED 또는 만료 전 HOLD (PLAN.md 5장). 만료 스케줄러가 아직 못 치운 HOLD는 자리를 차지하지 않는다.
    // idx_reservations_slot_status (time_slot_id, status) 인덱스를 탄다
    @Query("""
            select coalesce(sum(r.partySize), 0)
            from Reservation r
            where r.timeSlot.id = :slotId
              and (r.status = com.reservation.reservation.ReservationStatus.CONFIRMED
                   or (r.status = com.reservation.reservation.ReservationStatus.HOLD and r.holdExpiresAt > :now))
            """)
    long sumActivePartySize(@Param("slotId") Long slotId, @Param("now") LocalDateTime now);
}

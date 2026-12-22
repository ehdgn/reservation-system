package com.reservation.store;

import java.time.LocalDateTime;
import java.util.List;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface StoreRepository extends JpaRepository<Store, Long> {

    List<Store> findByOwnerIdOrderByIdDesc(Long ownerId);

    // 최근 확정·방문한 예약이 많은 순. 같으면 새로 등록한 가게부터 (예약이 없는 가게도 빈자리를 채운다).
    // 결제하지 않았거나 취소한 예약은 세지 않는다: 돈을 내지 않고도 순위를 올릴 수 있기 때문
    // shortcut: 가게마다 예약을 세므로 가게가 많아지면 느려진다. 9주차 부하 테스트에서 느리면 캐시한다
    @Query("""
            select s from Store s
            order by (select count(r) from Reservation r
                      where r.timeSlot.store = s and r.createdAt >= :from
                        and r.status in (com.reservation.reservation.ReservationStatus.CONFIRMED,
                                         com.reservation.reservation.ReservationStatus.VISITED)) desc, s.id desc
            """)
    List<Store> findPopular(@Param("from") LocalDateTime from, Limit limit);
}

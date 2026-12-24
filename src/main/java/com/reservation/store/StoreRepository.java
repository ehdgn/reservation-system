package com.reservation.store;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface StoreRepository extends JpaRepository<Store, Long> {

    List<Store> findByOwnerIdOrderByIdDesc(Long ownerId);

    Page<Store> findByListedTrue(Pageable pageable);

    // 최근 확정·방문한 예약이 많은 순. 같으면 새로 등록한 가게부터 (예약이 없는 가게도 빈자리를 채운다).
    // 결제하지 않았거나 취소한 예약은 세지 않는다: 돈을 내지 않고도 순위를 올릴 수 있기 때문
    // 가게마다 따로 세지 않고 한 번에 묶어 센다. 그래도 예약 20만 건에서 약 250ms라 StoreService가 결과를 캐시한다 (docs/load-test.md)
    @Query("""
            select s.id from Store s
            left join (select r.timeSlot.store.id as storeId, count(r) as teams from Reservation r
                       where r.createdAt >= :from
                         and r.status in (com.reservation.reservation.ReservationStatus.CONFIRMED,
                                          com.reservation.reservation.ReservationStatus.VISITED)
                       group by r.timeSlot.store.id) p on p.storeId = s.id
            where s.listed = true
            order by coalesce(p.teams, 0) desc, s.id desc
            """)
    List<Long> findPopularIds(@Param("from") LocalDateTime from, Limit limit);

    // 이미 있는 날짜면 그대로 둔다. 동시에 두 번 눌러도 기본키 충돌로 실패하지 않는다
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "INSERT INTO store_holidays (store_id, holiday_date) VALUES (:storeId, :date) ON DUPLICATE KEY UPDATE store_id = store_id", nativeQuery = true)
    void addHoliday(@Param("storeId") Long storeId, @Param("date") LocalDate date);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "DELETE FROM store_holidays WHERE store_id = :storeId AND holiday_date = :date", nativeQuery = true)
    void removeHoliday(@Param("storeId") Long storeId, @Param("date") LocalDate date);
}

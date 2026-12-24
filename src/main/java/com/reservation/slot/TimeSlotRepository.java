package com.reservation.slot;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TimeSlotRepository extends JpaRepository<TimeSlot, Long> {

    // SELECT ... FOR UPDATE: 트랜잭션이 끝날 때까지 이 슬롯 행을 잠가, 같은 슬롯 예약을 한 줄로 세운다 (PLAN.md 5장 비관적 락).
    // store는 join fetch 하지 않는다: 같이 잠기면 같은 가게의 다른 슬롯 예약까지 줄을 서게 된다
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from TimeSlot s where s.id = :id")
    Optional<TimeSlot> findByIdForUpdate(@Param("id") Long id);

    // 위의 락에 이어, 이용 시간이 겹치는 뒤 시간대를 이른 것부터 잠근다 (SlotService.lockStay)
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select s from TimeSlot s
            where s.store.id = :storeId and s.slotDate = :date and s.startTime > :after and s.startTime <= :to
            order by s.startTime
            """)
    List<TimeSlot> findFollowingForUpdate(@Param("storeId") Long storeId, @Param("date") LocalDate date,
                                          @Param("after") LocalTime after, @Param("to") LocalTime to);

    // 가게의 오늘부터 모든 시간대를 이른 것부터 잠근다 (WithdrawalService). 순서가 findFollowingForUpdate와 같아야 데드락이 나지 않는다
    @Query(nativeQuery = true, value = "SELECT id FROM time_slots WHERE store_id = :storeId AND slot_date >= :from ORDER BY slot_date, start_time FOR UPDATE")
    List<Long> lockFrom(@Param("storeId") Long storeId, @Param("from") LocalDate from);

    // 대기열 입장권이 이 슬롯의 가게 것인지 확인할 때 쓴다. 가게 ID는 슬롯 행에 있어 가게 테이블은 읽지 않는다
    @Query("select s.store.id from TimeSlot s where s.id = :id")
    Optional<Long> findStoreIdById(@Param("id") Long id);

    // 이 슬롯들과 같은 가게, 같은 날의 모든 슬롯 (겹치는 앞뒤 시간대까지 봐야 남은 자리를 알 수 있다)
    @Query("""
            select distinct d from TimeSlot s
            join TimeSlot d on d.store = s.store and d.slotDate = s.slotDate
            join fetch d.store
            where s.id in :ids
            """)
    List<TimeSlot> findSameDayWithStore(@Param("ids") List<Long> ids);

    // 아래 둘은 uk_time_slots_store_date_time (store_id, slot_date, start_time) 인덱스를 탄다
    List<TimeSlot> findByStoreIdAndSlotDateOrderByStartTime(Long storeId, LocalDate slotDate);

    List<TimeSlot> findByStoreIdAndSlotDateBetween(Long storeId, LocalDate from, LocalDate to);
}

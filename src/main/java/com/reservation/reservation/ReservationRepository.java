package com.reservation.reservation;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.LockModeType;
import com.reservation.member.Role;
import com.reservation.slot.TimeSlot;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

// "유효 예약"(CONFIRMED 또는 만료 전 HOLD) 조건은 이 파일에만 둔다. 쿼리마다 조건이 달라지면 화면마다 다른 숫자가 나온다.
// 기준 시각(:now)은 항상 앱의 Clock에서 받는다 (DB의 NOW()와 섞으면 테스트에서 시간을 고정할 수 없다)
public interface ReservationRepository extends JpaRepository<Reservation, Long> {

    // 자리를 차지하는 예약 = 유효 예약 + 방문 완료. 방문 처리한 손님은 아직 앉아 있어 다음 시간대의 자리를 쓴다.
    // 노쇼는 오지 않았으니 자리가 난다
    String SEATED = """
            (r.status in (com.reservation.reservation.ReservationStatus.CONFIRMED, com.reservation.reservation.ReservationStatus.VISITED)
             or (r.status = com.reservation.reservation.ReservationStatus.HOLD and r.holdExpiresAt > :now))
            """;

    // 가게의 하루 중 [from, to]에 시작하는 예약 인원을 시간대별로. 예약이 없는 시간대는 결과에 나오지 않는다.
    // uk_time_slots_store_date_time으로 시간대를 찾고 idx_reservations_slot_status로 예약을 찾는다
    @Query("select s.id as slotId, s.startTime as startTime, sum(r.partySize) as used from Reservation r join r.timeSlot s"
            + " where s.store.id = :storeId and s.slotDate = :date and s.startTime between :from and :to and " + SEATED
            + " group by s.id, s.startTime")
    List<SlotUsage> sumSeatedBetween(@Param("storeId") Long storeId, @Param("date") LocalDate date,
                                     @Param("from") LocalTime from, @Param("to") LocalTime to, @Param("now") LocalDateTime now);

    // 여러 슬롯의 사용 인원을 한 번에 (슬롯 목록 조회에서 N+1을 피하려고). 예약이 없는 슬롯은 결과에 나오지 않는다
    @Query("select s.id as slotId, s.startTime as startTime, sum(r.partySize) as used from Reservation r join r.timeSlot s"
            + " where s.id in :slotIds and " + SEATED + " group by s.id, s.startTime")
    List<SlotUsage> sumSeatedBySlotIds(@Param("slotIds") List<Long> slotIds, @Param("now") LocalDateTime now);

    // 같은 회원·같은 슬롯에 유효 예약이 이미 있나 (불변식 2). 취소·만료된 예약은 남아 있어야 해서 UNIQUE 제약으로 못 막는다
    @Query("""
            select count(r) > 0
            from Reservation r
            where r.member.id = :memberId and r.timeSlot.id = :slotId
              and (r.status = com.reservation.reservation.ReservationStatus.CONFIRMED
                   or (r.status = com.reservation.reservation.ReservationStatus.HOLD and r.holdExpiresAt > :now))
            """)
    boolean existsActiveByMemberAndSlot(@Param("memberId") Long memberId, @Param("slotId") Long slotId,
                                        @Param("now") LocalDateTime now);

    // 결제하지 않고 맡아 둔 예약이 있나 (한 사람이 여러 자리를 막지 못하게 1개로 제한). member_id 외래키 인덱스를 탄다
    @Query("""
            select count(r) > 0
            from Reservation r
            where r.member.id = :memberId
              and r.status = com.reservation.reservation.ReservationStatus.HOLD and r.holdExpiresAt > :now
            """)
    boolean existsUnpaidByMember(@Param("memberId") Long memberId, @Param("now") LocalDateTime now);

    // 손님이 그날 가기로 한 시간대. 모든 가게를 본다. 겹치는지는 가게마다 다른 이용 시간을 알아야 해서 TimeSlot.overlaps가 판단한다.
    // member_id 외래키 인덱스를 탄다
    @Query("""
            select s from Reservation r join r.timeSlot s join fetch s.store
            where r.member.id = :memberId and s.slotDate = :date
              and r.status = com.reservation.reservation.ReservationStatus.CONFIRMED
            """)
    List<TimeSlot> findConfirmedSlots(@Param("memberId") Long memberId, @Param("date") LocalDate date);

    // 탈퇴를 막는 예약: 오늘부터의 확정 예약(시작했어도 방문 처리 전이면 포함)과 결제를 기다리는 예약
    String UPCOMING = """
            ((r.status = com.reservation.reservation.ReservationStatus.CONFIRMED and r.timeSlot.slotDate >= :today)
             or (r.status = com.reservation.reservation.ReservationStatus.HOLD and r.holdExpiresAt > :now))
            """;

    @Query("select count(r) > 0 from Reservation r where r.member.id = :memberId and " + UPCOMING)
    boolean existsUpcomingByMember(@Param("memberId") Long memberId, @Param("today") LocalDate today, @Param("now") LocalDateTime now);

    @Query("select count(r) > 0 from Reservation r where r.timeSlot.store.id = :storeId and r.timeSlot.slotDate >= :today and " + UPCOMING)
    boolean existsUpcomingByStore(@Param("storeId") Long storeId, @Param("today") LocalDate today, @Param("now") LocalDateTime now);

    // 조건부 UPDATE: 지금 상태가 :from일 때만 바꾼다. 바뀐 행이 0이면 다른 요청이 먼저 바꾼 것 (PLAN.md 4장 전이표).
    // HOLD는 만료 전일 때만 바꿀 수 있다 → 만료와 동시에 들어온 요청도 안전하다.
    // 벌크 UPDATE는 JPA의 수정 시각 자동 기록(@LastModifiedDate)을 거치지 않으므로 updatedAt을 직접 넣는다
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update Reservation r
            set r.status = :to, r.canceledBy = :canceledBy, r.updatedAt = :now
            where r.id = :id and r.status = :from
              and (r.status <> com.reservation.reservation.ReservationStatus.HOLD or r.holdExpiresAt > :now)
            """)
    int changeStatus(@Param("id") Long id, @Param("from") ReservationStatus from, @Param("to") ReservationStatus to,
                     @Param("canceledBy") Role canceledBy, @Param("now") LocalDateTime now);

    // 만료 대상 찾기와 바꾸기를 나눈 이유: 한 번에 "만료된 HOLD 전부 UPDATE"를 하면 인덱스 범위를 잠가,
    // 같은 행을 PK로 잠그는 결제 승인과 락 순서가 엇갈려 데드락이 날 수 있다. idx_reservations_status_expires를 탄다
    @Query("""
            select r.id from Reservation r
            where r.status = com.reservation.reservation.ReservationStatus.HOLD and r.holdExpiresAt <= :now
            order by r.holdExpiresAt
            """)
    List<Long> findExpiredHoldIds(@Param("now") LocalDateTime now, Limit limit);

    // changeStatus와 반대 조건(만료 시각이 지남)이라, 같은 순간에 결제 승인과 만료가 둘 다 성공할 수 없다
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update Reservation r
            set r.status = com.reservation.reservation.ReservationStatus.EXPIRED, r.updatedAt = :now
            where r.id = :id and r.status = com.reservation.reservation.ReservationStatus.HOLD and r.holdExpiresAt <= :now
            """)
    int expireHold(@Param("id") Long id, @Param("now") LocalDateTime now);

    // 결제 확정용 (ReservationService.confirmPaid)
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from Reservation r where r.id = :id")
    Optional<Reservation> findByIdForUpdate(@Param("id") Long id);

    // 상세 조회·상태 변경용. 슬롯·가게를 한 번에 가져와 권한 확인 때 추가 쿼리가 나가지 않게 한다
    @Query("select r from Reservation r join fetch r.timeSlot s join fetch s.store where r.id = :id")
    Optional<Reservation> findWithSlotAndStore(@Param("id") Long id);

    // 내 예약 목록. 응답에 슬롯·가게 정보가 필요해서 같이 가져온다 (예약마다 따로 조회하는 N+1 방지)
    @EntityGraph(attributePaths = {"timeSlot", "timeSlot.store"})
    Page<Reservation> findByMemberId(Long memberId, Pageable pageable);

    // 가게의 날짜별 예약 현황 (사장님이 방문·노쇼 처리할 때 보는 목록)
    @Query("""
            select r from Reservation r
            join fetch r.timeSlot s join fetch r.member
            where s.store.id = :storeId and s.slotDate = :date
            order by s.startTime, r.id
            """)
    List<Reservation> findByStoreAndDate(@Param("storeId") Long storeId, @Param("date") LocalDate date);

    // 사장님의 가게마다 그날 오는 손님 (결제 대기·취소·노쇼 제외). 예약이 없는 가게는 결과에 나오지 않는다
    @Query("""
            select s.store.id as storeId, count(r) as teams, sum(r.partySize) as guests
            from Reservation r join r.timeSlot s
            where s.store.owner.id = :ownerId and s.slotDate = :date
              and r.status in (com.reservation.reservation.ReservationStatus.CONFIRMED, com.reservation.reservation.ReservationStatus.VISITED)
            group by s.store.id
            """)
    List<StoreVisits> countVisitsByOwner(@Param("ownerId") Long ownerId, @Param("date") LocalDate date);

    // 새 인덱스는 만들지 않았다. member_id 외래키 인덱스와 (status, hold_expires_at) 중 MySQL이 데이터 양을 보고 고른다 (docs/ERD.md)
    @Query("""
            select count(r) from Reservation r
            where r.member.id = :memberId
              and r.status = com.reservation.reservation.ReservationStatus.NO_SHOW
              and r.timeSlot.slotDate >= :from
            """)
    long countNoShowsSince(@Param("memberId") Long memberId, @Param("from") LocalDate from);

    // 노쇼 예약은 처리한 뒤 다시 바뀌지 않으므로 updatedAt이 곧 노쇼로 처리한 시각이다
    @Query("""
            select r.timeSlot.slotDate as visitDate, r.updatedAt as markedAt from Reservation r
            where r.member.id = :memberId
              and r.status = com.reservation.reservation.ReservationStatus.NO_SHOW
            """)
    List<NoShow> findNoShows(@Param("memberId") Long memberId);

    interface NoShow {
        LocalDate getVisitDate();

        LocalDateTime getMarkedAt();
    }

    interface StoreVisits {
        Long getStoreId();

        long getTeams();

        long getGuests();
    }

    interface SlotUsage {
        Long getSlotId();

        LocalTime getStartTime();

        Long getUsed();
    }
}

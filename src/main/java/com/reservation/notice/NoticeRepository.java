package com.reservation.notice;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface NoticeRepository extends JpaRepository<Notice, Long> {

    // 이미 있으면 아무것도 하지 않는다. 서버 여러 대가 같은 알림을 동시에 만들어도 한 건만 남는다.
    // INSERT IGNORE는 중복이 아닌 오류까지 숨겨서 쓰지 않았다
    @Transactional
    @Modifying
    @Query(nativeQuery = true, value = """
            INSERT INTO notices (reservation_id, time_slot_id, member_id, type, status, attempts, next_attempt_at, created_at, updated_at)
            VALUES (:reservationId, :slotId, :memberId, :type, :status, 0, :now, :now, :now)
            ON DUPLICATE KEY UPDATE id = id
            """)
    void add(@Param("reservationId") Long reservationId, @Param("slotId") Long slotId, @Param("memberId") Long memberId,
             @Param("type") String type, @Param("status") String status, @Param("now") LocalDateTime now);

    @Query("select r.member.id from Reservation r where r.id = :reservationId")
    Long findMemberId(@Param("reservationId") Long reservationId);

    // 알림 문장에 가게와 시간이 들어가 같이 가져온다 (알림마다 따로 조회하는 N+1 방지)
    @EntityGraph(attributePaths = {"reservation.timeSlot.store", "timeSlot.store"})
    Page<Notice> findByMemberId(Long memberId, Pageable pageable);

    @EntityGraph(attributePaths = {"reservation.timeSlot.store", "timeSlot.store"})
    Optional<Notice> findFirstByMemberIdAndReadAtIsNullOrderByIdDesc(Long memberId);

    long countByMemberIdAndReadAtIsNull(Long memberId);

    @Modifying
    @Query("delete from Notice n where n.member.id = :memberId")
    void deleteByMemberId(@Param("memberId") Long memberId);

    // 남의 알림 번호를 넣어도 자기 것만 바뀐다
    @Transactional
    @Modifying
    @Query("""
            update Notice n set n.readAt = :now
            where n.member.id = :memberId and n.id <= :upTo and n.readAt is null
            """)
    int markRead(@Param("memberId") Long memberId, @Param("upTo") Long upTo, @Param("now") LocalDateTime now);

    // 그날 방문하는 확정 예약 중 알림을 만들지 않은 것. 방금 예약한 손님에게는 필요 없으므로 bookedBefore 전에 한 예약만
    @Query("""
            select r.id from Reservation r join r.timeSlot s
            where s.slotDate = :date and r.createdAt < :bookedBefore
              and r.status = com.reservation.reservation.ReservationStatus.CONFIRMED
              and not exists (select n.id from Notice n
                              where n.reservation = r and n.type = com.reservation.notice.NoticeType.VISIT_REMINDER)
            """)
    List<Long> findReservationsToRemind(@Param("date") LocalDate date, @Param("bookedBefore") LocalDateTime bookedBefore);

    // 메일을 쓰는 데 필요한 정보를 한 번에 읽는다 (N+1 방지). idx_notices_status_next를 탄다
    @Query("""
            select n from Notice n
            join fetch n.member
            left join fetch n.reservation r left join fetch r.timeSlot rs left join fetch rs.store
            left join fetch n.timeSlot s left join fetch s.store
            where n.status = com.reservation.notice.NoticeStatus.PENDING and n.nextAttemptAt <= :now
            order by n.nextAttemptAt
            """)
    List<Notice> findSendable(@Param("now") LocalDateTime now, Limit limit);

    // 1이면 내가 맡았다. 다음 시도 시각을 미리 미뤄 두어, 다른 서버가 같은 메일을 보내지 않고 내가 멈춰도 그때 다시 시도된다
    @Transactional
    @Modifying
    @Query("""
            update Notice n set n.attempts = n.attempts + 1, n.nextAttemptAt = :retryAt, n.updatedAt = :now
            where n.id = :id and n.status = com.reservation.notice.NoticeStatus.PENDING and n.nextAttemptAt <= :now
            """)
    int claim(@Param("id") Long id, @Param("retryAt") LocalDateTime retryAt, @Param("now") LocalDateTime now);

    @Transactional
    @Modifying
    @Query("""
            update Notice n set n.status = :status, n.updatedAt = :now
            where n.id = :id and n.status = com.reservation.notice.NoticeStatus.PENDING
            """)
    void finish(@Param("id") Long id, @Param("status") NoticeStatus status, @Param("now") LocalDateTime now);
}

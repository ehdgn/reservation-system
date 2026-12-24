package com.reservation.vacancy;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface VacancyWatchRepository extends JpaRepository<VacancyWatch, Long> {

    // 아직 기다리는 신청: 시작 전이고, 신청한 뒤에 그 시간을 예약한 적이 없다.
    // 예약이 끝날 때 신청을 지우지 않고 여기서 거르는 이유: 가장 몰리는 예약 트랜잭션에 쿼리를 더하지 않는다.
    // 예약했다가 취소한 손님도 거른다. 자기가 내놓은 자리를 "자리가 났어요"라고 알리게 되기 때문
    String WAITING = """
            (s.slotDate > :today or (s.slotDate = :today and s.startTime > :time))
            and not exists (select r.id from Reservation r
                            where r.timeSlot = s and r.member = w.member and r.createdAt >= w.createdAt)
            """;

    // 이미 신청했으면 인원만 바꾸고 새로 신청한 것으로 친다
    @Modifying
    @Query(nativeQuery = true, value = """
            INSERT INTO vacancy_watches (time_slot_id, member_id, party_size, created_at, updated_at)
            VALUES (:slotId, :memberId, :partySize, :now, :now)
            ON DUPLICATE KEY UPDATE party_size = :partySize, created_at = :now, updated_at = :now
            """)
    void save(@Param("slotId") Long slotId, @Param("memberId") Long memberId, @Param("partySize") int partySize,
              @Param("now") LocalDateTime now);

    @Transactional
    @Modifying
    @Query("delete from VacancyWatch w where w.timeSlot.id = :slotId and w.member.id = :memberId")
    void delete(@Param("slotId") Long slotId, @Param("memberId") Long memberId);

    @Modifying
    @Query("delete from VacancyWatch w where w.member.id = :memberId")
    void deleteByMemberId(@Param("memberId") Long memberId);

    // 1이면 내가 맡았다. 서버 여러 대가 같은 신청을 보고 있어도 한 대만 알린다
    @Modifying
    @Query("delete from VacancyWatch w where w.id = :id and w.partySize <= :seats")
    int claim(@Param("id") Long id, @Param("seats") int seats);

    @Transactional
    @Modifying
    @Query("delete from VacancyWatch w where w.timeSlot.id in (select s.id from TimeSlot s where s.slotDate < :today)")
    int deletePast(@Param("today") LocalDate today);

    @Query("select distinct s.id from VacancyWatch w join w.timeSlot s where " + WAITING)
    List<Long> findWatchedSlotIds(@Param("today") LocalDate today, @Param("time") LocalTime time);

    // 먼저 신청한 손님부터
    @Query("select w from VacancyWatch w join w.timeSlot s where s.id = :slotId and w.partySize <= :seats and " + WAITING
            + " order by w.createdAt, w.id")
    List<VacancyWatch> findSatisfied(@Param("slotId") Long slotId, @Param("seats") int seats,
                                     @Param("today") LocalDate today, @Param("time") LocalTime time);

    @Query("select w from VacancyWatch w join fetch w.timeSlot s join fetch s.store where w.member.id = :memberId and " + WAITING
            + " order by s.slotDate, s.startTime")
    List<VacancyWatch> findMine(@Param("memberId") Long memberId, @Param("today") LocalDate today, @Param("time") LocalTime time);
}

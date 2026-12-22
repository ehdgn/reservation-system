package com.reservation.member;

import java.util.Optional;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MemberRepository extends JpaRepository<Member, Long> {

    // uk_members_email 인덱스를 탄다
    Optional<Member> findByEmail(String email);

    boolean existsByEmail(String email);

    // 같은 손님의 노쇼 처리를 한 줄로 세운다 (이유는 ReservationService.penalizeNoShow)
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from Member m where m.id = :id")
    Optional<Member> findByIdForUpdate(@Param("id") Long id);
}

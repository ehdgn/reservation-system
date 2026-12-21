package com.reservation.member;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

public interface MemberRepository extends JpaRepository<Member, Long> {

    // uk_members_email 인덱스를 탄다
    Optional<Member> findByEmail(String email);

    boolean existsByEmail(String email);
}

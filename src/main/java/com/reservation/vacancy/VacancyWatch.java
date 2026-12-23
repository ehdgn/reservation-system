package com.reservation.vacancy;

import com.reservation.global.entity.BaseTimeEntity;
import com.reservation.member.Member;
import com.reservation.slot.TimeSlot;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

// 빈자리 알림 신청. 만들기와 지우기는 VacancyWatchRepository의 쿼리로만 한다 (중복 방지와 조건부 DELETE)
@Entity
@Table(name = "vacancy_watches")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class VacancyWatch extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "time_slot_id")
    private TimeSlot timeSlot;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "member_id")
    private Member member;

    @Column(nullable = false)
    private int partySize;
}

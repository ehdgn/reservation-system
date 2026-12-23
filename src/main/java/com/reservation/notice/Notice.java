package com.reservation.notice;

import java.time.LocalDateTime;

import com.reservation.global.entity.BaseTimeEntity;
import com.reservation.member.Member;
import com.reservation.reservation.Reservation;
import com.reservation.slot.TimeSlot;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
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
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

// 만들기와 바꾸기는 NoticeRepository의 쿼리로만 한다 (중복 방지와 조건부 UPDATE)
@Entity
@Table(name = "notices")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Notice extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // 예약에 대한 알림이면 reservation, 빈자리 알림이면 timeSlot. 둘 중 하나만 있다 (ck_notices_target)
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "reservation_id")
    private Reservation reservation;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "time_slot_id")
    private TimeSlot timeSlot;

    // 받는 사람. 예약에서도 알 수 있지만 따로 둔다 (이유는 V9__vacancy_watches.sql)
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "member_id")
    private Member member;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false)
    private NoticeType type;

    // 손님이 알림함에서 본 시각. null이면 읽지 않음
    private LocalDateTime readAt;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false)
    private NoticeStatus status;

    @Column(nullable = false)
    private int attempts;

    @Column(nullable = false)
    private LocalDateTime nextAttemptAt;

    public TimeSlot slot() {
        return reservation == null ? timeSlot : reservation.getTimeSlot();
    }
}

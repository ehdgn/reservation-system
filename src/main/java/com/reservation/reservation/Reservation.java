package com.reservation.reservation;

import java.time.LocalDateTime;
import java.util.Objects;

import com.reservation.global.entity.BaseTimeEntity;
import com.reservation.member.Member;
import com.reservation.member.Role;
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

// 상태 변경은 ReservationService 한 곳에서, 현재 상태를 조건에 넣은 UPDATE로만 한다 (PLAN.md 4장)
@Entity
@Table(name = "reservations")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Reservation extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "member_id")
    private Member member;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "time_slot_id")
    private TimeSlot timeSlot;

    @Column(nullable = false)
    private int partySize;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false)
    private ReservationStatus status;

    // 취소한 쪽. 취소되지 않았거나 이 칸이 생기기 전에 취소됐으면 null
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    private Role canceledBy;

    // 예약 시점의 예약금. 가게가 나중에 1인당 예약금을 바꿔도 이 값은 유지
    @Column(nullable = false)
    private int depositAmount;

    @Column(nullable = false)
    private LocalDateTime holdExpiresAt;

    // 결제 대기 시간 (PLAN.md 4장)
    public static final int HOLD_MINUTES = 10;

    // 새 예약은 항상 HOLD로 시작하므로 상태를 밖에서 받지 않는다.
    // 현재 시각은 서비스가 Clock에서 읽어 넘긴다 (테스트에서 시간을 고정할 수 있도록)
    public static Reservation hold(Member member, TimeSlot timeSlot, int partySize, LocalDateTime now) {
        if (partySize <= 0) throw new IllegalArgumentException("예약 인원은 1명 이상이어야 합니다: " + partySize);

        Reservation reservation = new Reservation();
        reservation.member = Objects.requireNonNull(member, "회원은 필수입니다");
        reservation.timeSlot = Objects.requireNonNull(timeSlot, "슬롯은 필수입니다");
        reservation.partySize = partySize;
        reservation.status = ReservationStatus.HOLD;
        reservation.depositAmount = timeSlot.getStore().getDepositPerPerson() * partySize;
        // 시작 직전 예약은 시작 시각까지만 기다린다. 시작한 뒤에 결제되면 취소도 못 하고 바로 노쇼가 될 수 있다
        LocalDateTime expiresAt = Objects.requireNonNull(now, "현재 시각은 필수입니다").plusMinutes(HOLD_MINUTES);
        reservation.holdExpiresAt = expiresAt.isBefore(timeSlot.startsAt()) ? expiresAt : timeSlot.startsAt();
        return reservation;
    }

    // 만료 스케줄러가 아직 치우지 않았어도, 만료 시각이 지난 HOLD는 EXPIRED로 본다 (유효 예약 정의와 같은 기준)
    public ReservationStatus effectiveStatus(LocalDateTime now) {
        if (status == ReservationStatus.HOLD && !holdExpiresAt.isAfter(now)) {
            return ReservationStatus.EXPIRED;
        }
        return status;
    }
}

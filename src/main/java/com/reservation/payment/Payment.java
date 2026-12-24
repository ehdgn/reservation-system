package com.reservation.payment;

import java.time.LocalDateTime;

import com.reservation.global.entity.BaseTimeEntity;
import com.reservation.reservation.Reservation;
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

// 예약 하나에 결제 시도가 여러 건일 수 있음. APPROVED는 최대 1건 (ReservationService.confirmPaid에서 보장)
@Entity
@Table(name = "payments")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Payment extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "reservation_id")
    private Reservation reservation;

    // 결제 시도마다 우리가 만드는 주문번호. 콜백 주소에 넣어 어떤 결제인지 찾는다
    @Column(nullable = false, unique = true)
    private String orderId;

    // 카카오페이 결제 고유번호
    @Column(nullable = false, unique = true)
    private String tid;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false)
    private PaymentStatus status;

    @Column(nullable = false)
    private int amount;

    // 돌려주기로 한 금액. 실제로 돌려준 금액은 canceledAmount
    @Column(nullable = false)
    private int refundAmount;

    @Column(nullable = false)
    private int canceledAmount;

    @Column(nullable = false)
    private int refundAttempts;

    // 다음에 환불을 시도할 시각
    private LocalDateTime nextRefundAt;

    // 마지막으로 환불에 실패한 이유. 운영자가 직접 돌려줬으면 refundNote와 refundHandledBy에 남긴다
    private String refundError;

    private String refundNote;

    private Long refundHandledBy;

    private LocalDateTime approvedAt;

    private LocalDateTime canceledAt;

    // 환불이 끝났을 때의 상태
    PaymentStatus refundedStatus() {
        return refundAmount == amount ? PaymentStatus.CANCELED : PaymentStatus.PARTIAL_CANCELED;
    }

    // 금액은 밖에서 받지 않고 예약의 예약금을 그대로 쓴다 (화면에서 보낸 금액을 믿으면 1원만 결제할 수 있다)
    public static Payment ready(Reservation reservation, String orderId, String tid) {
        Payment payment = new Payment();
        payment.reservation = reservation;
        payment.orderId = orderId;
        payment.tid = tid;
        payment.status = PaymentStatus.READY;
        payment.amount = reservation.getDepositAmount();
        return payment;
    }
}

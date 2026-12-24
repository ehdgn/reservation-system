package com.reservation.payment;

import java.time.LocalDateTime;

import com.reservation.reservation.Reservation;

// 운영자 화면의 환불 한 건. stopped가 false면 아직 자동으로 다시 시도하는 중이다
public record RefundCase(
        Long paymentId,
        boolean stopped,
        String storeName,
        LocalDateTime visitAt,
        String customerName,
        String customerPhone,
        int refundAmount,
        int attempts,
        String error,
        LocalDateTime nextRefundAt,
        LocalDateTime updatedAt,
        String tid
) {

    static RefundCase from(Payment payment) {
        Reservation reservation = payment.getReservation();
        return new RefundCase(payment.getId(), payment.getStatus() == PaymentStatus.REFUND_FAILED,
                reservation.getTimeSlot().getStore().getName(),
                reservation.getTimeSlot().getSlotDate().atTime(reservation.getTimeSlot().getStartTime()),
                reservation.getMember().getName(), reservation.getMember().getPhone(), payment.getRefundAmount(),
                payment.getRefundAttempts(), payment.getRefundError(), payment.getNextRefundAt(), payment.getUpdatedAt(), payment.getTid());
    }
}

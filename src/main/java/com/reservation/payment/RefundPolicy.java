package com.reservation.payment;

import java.time.LocalDateTime;

// 손님이 취소할 때의 환불 규칙 (PLAN.md 4장). 노쇼는 취소가 아니라서 여기까지 오지 않는다 = 환불 0
public final class RefundPolicy {

    private static final int FULL_REFUND_HOURS = 24;

    private RefundPolicy() {
    }

    // 시작 24시간 전까지(정각 포함) 전액, 그 뒤 시작 전까지 절반(원 단위 버림)
    public static int refundAmount(int paidAmount, LocalDateTime now, LocalDateTime slotStartsAt) {
        return now.isAfter(fullRefundUntil(slotStartsAt)) ? paidAmount / 2 : paidAmount;
    }

    public static LocalDateTime fullRefundUntil(LocalDateTime slotStartsAt) {
        return slotStartsAt.minusHours(FULL_REFUND_HOURS);
    }
}

package com.reservation.payment;

// READY → APPROVING → APPROVED → REFUND_PENDING → REFUNDING → CANCELED / PARTIAL_CANCELED / REFUND_FAILED
//   └────────┴→ FAILED
// 결제됐는지 하루 동안 확인하지 못하면 APPROVING → REFUND_FAILED. 다시 물어 돈이 나가지 않았으면 REFUNDING → FAILED
public enum PaymentStatus {
    READY,            // 결제 화면으로 보냄
    APPROVING,        // 카카오페이에 승인을 요청함. 결과를 못 들으면 여기 남는다
    APPROVED,         // 결제 완료
    FAILED,           // 결제되지 않음
    REFUND_PENDING,   // 환불하기로 함 (예약 취소와 같은 트랜잭션에서 기록)
    REFUNDING,        // 카카오페이에 환불을 요청함
    CANCELED,         // 전액 환불 완료
    PARTIAL_CANCELED, // 일부 환불 완료
    REFUND_FAILED     // 여러 번 실패했거나 결제됐는지 확인하지 못해 멈춤. 운영자가 처리한다 (RefundDeskService)
}

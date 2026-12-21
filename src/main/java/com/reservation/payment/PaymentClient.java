package com.reservation.payment;

import java.time.LocalDateTime;

// 외부 결제사와의 경계. 테스트·CI에서는 가짜 구현으로 바꿔 끼운다 (PLAN.md 4장).
// 모든 메서드는 네트워크를 타므로 DB 트랜잭션 안에서 부르지 않는다
public interface PaymentClient {

    Ready ready(String orderId, Long memberId, int amount);

    // 결제된 시각을 돌려준다
    LocalDateTime approve(String tid, String orderId, Long memberId, int amount, String pgToken);

    void cancel(String tid, int cancelAmount);

    Order getOrder(String tid);

    record Ready(String tid, String redirectPcUrl, String redirectMobileUrl) {
    }

    // approvedAt은 결제되지 않았으면 null
    record Order(boolean paid, LocalDateTime approvedAt, int canceledAmount) {
    }
}

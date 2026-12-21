package com.reservation.payment;

// 화면은 접속 환경에 맞는 주소로 손님을 보낸다
public record PaymentReadyResponse(String orderId, String redirectPcUrl, String redirectMobileUrl) {
}

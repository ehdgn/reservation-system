package com.reservation.payment;

import lombok.Getter;

// rejected = true:  결제사가 분명히 거절했다 (4xx). 돈은 움직이지 않았다.
// rejected = false: 시간 초과·5xx·연결 끊김. 결제가 됐는지 알 수 없으므로 실패로 처리하면 안 된다
@Getter
public class PaymentClientException extends RuntimeException {

    private final boolean rejected;

    public PaymentClientException(boolean rejected, String message, Throwable cause) {
        super(message, cause);
        this.rejected = rejected;
    }
}

package com.reservation.payment;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

// 어떻게 돌려줬는지. 나중에 확인할 수 있게 반드시 적는다
public record CompleteRefundRequest(@NotBlank @Size(max = 200) String note) {
}

package com.reservation.member;

import jakarta.validation.constraints.NotBlank;

public record WithdrawRequest(@NotBlank String password) {
}

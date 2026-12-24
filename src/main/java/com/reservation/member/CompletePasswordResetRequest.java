package com.reservation.member;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CompletePasswordResetRequest(
        @NotBlank @Size(max = 100) String token,
        @NotBlank @Size(min = 8, max = 64) String password
) {
}

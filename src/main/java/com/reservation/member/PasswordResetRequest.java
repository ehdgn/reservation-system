package com.reservation.member;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record PasswordResetRequest(@NotBlank @Email @Size(max = 255) @Pattern(regexp = Member.EMAIL_CHARS, message = Member.EMAIL_CHARS_MESSAGE) String email) {
}

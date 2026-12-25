package com.reservation.member;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

// 사용자 입력 형식 검증은 요청 DTO에서 (CLAUDE.md: 클라이언트 입력은 전부 검증)
public record SignUpRequest(
        @NotBlank @Email @Size(max = 255) @Pattern(regexp = Member.EMAIL_CHARS, message = Member.EMAIL_CHARS_MESSAGE) String email,
        // BCrypt는 72바이트까지만 받는다. 한글은 한 글자가 3바이트라 바이트 수는 MemberService에서 확인한다
        @NotBlank @Size(min = 8, max = 64) String password,
        @NotBlank @Size(max = 50) String name,
        @NotBlank @Pattern(regexp = "^\\d{2,3}-\\d{3,4}-\\d{4}$", message = "010-1234-5678 형식이어야 합니다") String phone,
        // shortcut: 누구나 사장님으로 가입할 수 있다. 실서비스라면 사업자 인증 단계가 필요
        @NotNull Role role
) {
}

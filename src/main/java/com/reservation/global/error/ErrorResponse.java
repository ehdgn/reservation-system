package com.reservation.global.error;

// 모든 에러 응답 형식: { "error": { "code", "message", "details" } }
public record ErrorResponse(Error error) {

    public record Error(String code, String message, String details) {
    }

    public static ErrorResponse of(ErrorCode code, String details) {
        return new ErrorResponse(new Error(code.name(), code.getMessage(), details));
    }
}

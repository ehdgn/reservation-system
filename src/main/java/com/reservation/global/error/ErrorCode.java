package com.reservation.global.error;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

// 에러 코드는 이 enum 한 곳에서 관리한다 (원칙). 도메인 코드(SLOT_FULL 등)는 기능을 만들 때 추가
@Getter
@RequiredArgsConstructor
public enum ErrorCode {

    INVALID_INPUT(HttpStatus.BAD_REQUEST, "입력값이 올바르지 않습니다."),
    UNAUTHORIZED(HttpStatus.UNAUTHORIZED, "로그인이 필요합니다."),
    FORBIDDEN(HttpStatus.FORBIDDEN, "권한이 없습니다."),
    RESOURCE_NOT_FOUND(HttpStatus.NOT_FOUND, "요청한 자원을 찾을 수 없습니다."),
    METHOD_NOT_ALLOWED(HttpStatus.METHOD_NOT_ALLOWED, "지원하지 않는 요청 방식입니다."),
    INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "서버 오류가 발생했습니다."),

    // 회원
    LOGIN_FAILED(HttpStatus.UNAUTHORIZED, "이메일 또는 비밀번호가 올바르지 않습니다."),
    TOO_MANY_ATTEMPTS(HttpStatus.TOO_MANY_REQUESTS, "시도가 너무 많습니다. 10분 뒤에 다시 시도해 주세요."),
    EMAIL_DUPLICATED(HttpStatus.CONFLICT, "이미 가입된 이메일입니다."),
    PASSWORD_RESET_INVALID(HttpStatus.BAD_REQUEST, "링크가 만료되었거나 이미 사용되었습니다. 새 링크를 받아 주세요."),
    PASSWORD_MISMATCH(HttpStatus.BAD_REQUEST, "비밀번호가 올바르지 않습니다."),
    UPCOMING_RESERVATION_EXISTS(HttpStatus.CONFLICT, "오늘이나 앞으로의 예약이 있습니다. 예약을 취소하거나 방문일이 지난 뒤 탈퇴해 주세요."),
    REFUND_IN_PROGRESS(HttpStatus.CONFLICT, "끝나지 않은 결제나 환불이 있습니다. 환불이 끝난 뒤 탈퇴해 주세요."),

    // 예약
    SLOT_FULL(HttpStatus.CONFLICT, "남은 자리가 부족합니다."),
    PARTY_SIZE_EXCEEDED(HttpStatus.BAD_REQUEST, "한 번에 예약할 수 있는 인원을 넘었습니다."),
    BOOKING_NOT_OPEN(HttpStatus.CONFLICT, "아직 예약이 열리지 않았습니다."),
    STORE_CLOSED(HttpStatus.CONFLICT, "가게가 쉬는 날입니다. 다른 날짜를 골라 주세요."),
    SLOT_CLOSED(HttpStatus.CONFLICT, "이미 시작된 시간대는 예약할 수 없습니다."),
    DUPLICATE_RESERVATION(HttpStatus.CONFLICT, "이미 이 시간대에 예약이 있습니다."),
    OVERLAPPING_RESERVATION(HttpStatus.CONFLICT, "이용 시간이 겹치는 다른 예약이 있습니다. 다른 시간을 고르거나 그 예약을 먼저 취소해 주세요."),
    UNPAID_RESERVATION_EXISTS(HttpStatus.CONFLICT, "결제를 기다리는 예약이 있습니다. 먼저 결제하거나 취소해 주세요."),
    RESERVATION_RESTRICTED(HttpStatus.FORBIDDEN, "노쇼가 반복되어 당분간 예약할 수 없습니다."),
    INVALID_STATUS_TRANSITION(HttpStatus.CONFLICT, "지금 상태에서는 이 변경을 할 수 없습니다."),

    // 결제
    PAYMENT_UNAVAILABLE(HttpStatus.BAD_GATEWAY, "결제 서비스에 연결할 수 없습니다. 잠시 후 다시 시도해 주세요."),

    // 대기열
    QUEUE_PASS_REQUIRED(HttpStatus.TOO_MANY_REQUESTS, "대기열에서 순서를 기다린 뒤 예약할 수 있습니다."),

    // 슬롯
    CAPACITY_BELOW_RESERVED(HttpStatus.CONFLICT, "이미 예약된 인원보다 정원을 작게 줄일 수 없습니다."),
    SLOT_ALREADY_EXISTS(HttpStatus.CONFLICT, "같은 시간대 슬롯이 이미 있습니다.");

    private final HttpStatus status;
    private final String message;
}

package com.reservation.notice;

public enum NoticeStatus {
    PENDING, // 보내야 함
    SENT,
    SKIPPED, // 보내기 전에 예약이 취소되는 등 필요 없어짐
    FAILED   // 여러 번 실패해 포기함
}

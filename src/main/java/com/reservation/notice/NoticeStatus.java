package com.reservation.notice;

// 메일을 보내는 일의 상태. 알림함에는 이 상태와 상관없이 보인다
public enum NoticeStatus {
    PENDING, // 보내야 함
    SENT,
    SKIPPED, // 보내기 전에 예약이 취소되는 등 필요 없어졌거나, 메일을 받을 수 없는 예시 주소
    FAILED,  // 여러 번 실패해 포기함
    NO_MAIL  // 알림함에만 남기는 알림
}

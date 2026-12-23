package com.reservation.notice;

// 종 모양에 보일 숫자와 가장 최근 알림 하나. 읽지 않은 알림이 없으면 latest는 null
public record UnreadNotices(long count, NoticeResponse latest) {
}

package com.reservation.notice;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

// 모든 알림은 알림함에 남는다. 메일은 사이트에 오지 않아도 꼭 알아야 하는 것만 보낸다
@Getter
@RequiredArgsConstructor
public enum NoticeType {
    VISIT_REMINDER("예약을 알려드려요", true),              // 방문 전날
    STORE_CANCELED("예약이 가게 사정으로 취소됐어요", true),
    CONFIRMED("예약이 확정됐어요", false),
    REFUNDED("예약금을 돌려드렸어요", false),
    VACANCY("자리가 났어요", true);

    private final String title;
    private final boolean mailed;
}

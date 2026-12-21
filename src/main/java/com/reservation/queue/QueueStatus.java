package com.reservation.queue;

public enum QueueStatus {
    WAITING,  // 줄 서는 중
    ADMITTED  // 입장함. 만료 시각까지 예약할 수 있다
}

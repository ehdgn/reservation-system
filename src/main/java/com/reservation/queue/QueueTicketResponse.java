package com.reservation.queue;

import java.time.LocalDateTime;

// ahead: 내 앞에 있는 사람 수. passExpiresAt: 입장한 경우에만 있다
public record QueueTicketResponse(String id, QueueStatus status, long ahead, LocalDateTime passExpiresAt) {
}

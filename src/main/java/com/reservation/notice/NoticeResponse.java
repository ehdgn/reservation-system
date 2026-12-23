package com.reservation.notice;

import java.time.LocalDateTime;

public record NoticeResponse(Long id, NoticeType type, String title, String message, String link, boolean read, LocalDateTime createdAt) {
}

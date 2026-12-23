package com.reservation.notice;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

// 화면에서 본 알림까지만 읽음으로 바꾼다. "모두 읽음"으로 하면 화면을 보는 사이에 온 알림까지 읽은 것이 된다
public record ReadNoticesRequest(@NotNull @Positive Long readUpTo) {
}

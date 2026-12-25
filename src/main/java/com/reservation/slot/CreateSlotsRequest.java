package com.reservation.slot;

import java.time.LocalDate;

import jakarta.validation.constraints.NotNull;

// 기간 안의 날짜마다 가게 영업 설정대로 슬롯을 만든다. 날짜끼리 비교하는 규칙(오늘 이후, 최대 62일)은 서비스에서
public record CreateSlotsRequest(@NotNull LocalDate from, @NotNull LocalDate to) {
}

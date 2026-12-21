package com.reservation.reservation;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

// 형식 검증만. "가게의 최대 인원 이하"는 가게 정보를 봐야 해서 서비스에서 확인한다
public record CreateReservationRequest(@NotNull Long slotId, @Positive @Max(20) int partySize) {
}

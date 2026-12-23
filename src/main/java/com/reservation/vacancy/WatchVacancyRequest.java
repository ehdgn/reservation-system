package com.reservation.vacancy;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Positive;

// "가게의 최대 인원 이하"는 가게 정보를 봐야 해서 서비스에서 확인한다 (CreateReservationRequest와 같다)
public record WatchVacancyRequest(@Positive @Max(20) int partySize) {
}

package com.reservation.reservation;

import jakarta.validation.constraints.NotNull;

public record ChangeStatusRequest(@NotNull ReservationStatus status) {
}

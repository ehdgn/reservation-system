package com.reservation.slot;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Positive;

public record ChangeCapacityRequest(@Positive @Max(500) int capacity) {
}

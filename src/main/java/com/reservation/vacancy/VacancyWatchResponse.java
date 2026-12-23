package com.reservation.vacancy;

import java.time.LocalDate;
import java.time.LocalTime;

import com.reservation.slot.TimeSlot;

public record VacancyWatchResponse(Long slotId, Long storeId, String storeName, LocalDate slotDate, LocalTime startTime, int partySize) {

    static VacancyWatchResponse from(VacancyWatch watch) {
        TimeSlot slot = watch.getTimeSlot();
        return new VacancyWatchResponse(slot.getId(), slot.getStore().getId(), slot.getStore().getName(),
                slot.getSlotDate(), slot.getStartTime(), watch.getPartySize());
    }
}

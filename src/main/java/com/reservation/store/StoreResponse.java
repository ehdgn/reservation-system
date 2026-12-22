package com.reservation.store;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;

public record StoreResponse(
        Long id,
        Long ownerId,
        String name,
        String address,
        String phone,
        LocalTime openTime,
        LocalTime closeTime,
        int slotIntervalMinutes,
        int defaultCapacity,
        int maxPartySize,
        int depositPerPerson,
        int bookingOpenDaysBefore,
        LocalTime bookingOpenTime
) {

    // owner는 지연 로딩이지만 getId()는 프록시에 이미 있는 값이라 추가 쿼리가 나가지 않는다
    public static StoreResponse from(Store store) {
        return new StoreResponse(store.getId(), store.getOwner().getId(), store.getName(), store.getAddress(),
                store.getPhone(), store.getOpenTime(), store.getCloseTime(), store.getSlotIntervalMinutes(),
                store.getDefaultCapacity(), store.getMaxPartySize(), store.getDepositPerPerson(),
                store.getBookingOpenDaysBefore(), store.getBookingOpenTime());
    }

    // 영업 종료 시각이 되는 순간부터는 닫힌 것으로 본다
    public boolean isOpenAt(LocalTime now) {
        return !now.isBefore(openTime) && now.isBefore(closeTime);
    }

    public LocalDateTime bookingOpensAt(LocalDate slotDate) {
        return Store.bookingOpensAt(slotDate, bookingOpenDaysBefore, bookingOpenTime);
    }
}

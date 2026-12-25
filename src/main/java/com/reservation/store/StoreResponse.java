package com.reservation.store;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.TextStyle;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

public record StoreResponse(
        Long id,
        Long ownerId,
        String name,
        String address,
        String phone,
        LocalTime openTime,
        LocalTime closeTime,
        int slotIntervalMinutes,
        int stayMinutes,
        int defaultCapacity,
        int maxPartySize,
        int depositPerPerson,
        int bookingOpenDaysBefore,
        LocalTime bookingOpenTime,
        boolean listed,
        List<DayOfWeek> closedDays,
        List<LocalDate> holidays,
        String logoUrl // 로고가 없으면 null
) {

    // owner는 지연 로딩이지만 getId()는 프록시에 이미 있는 값이라 추가 쿼리가 나가지 않는다
    public static StoreResponse from(Store store) {
        return new StoreResponse(store.getId(), store.getOwner().getId(), store.getName(), store.getAddress(),
                store.getPhone(), store.getOpenTime(), store.getCloseTime(), store.getSlotIntervalMinutes(), store.getStayMinutes(),
                store.getDefaultCapacity(), store.getMaxPartySize(), store.getDepositPerPerson(),
                store.getBookingOpenDaysBefore(), store.getBookingOpenTime(), store.isListed(),
                store.getClosedDays().stream().sorted().toList(), store.getHolidays().stream().sorted().toList(),
                store.getLogoId() == null ? null : "/api/v1/stores/%d/logo?v=%d".formatted(store.getId(), store.getLogoId()));
    }

    // 영업 종료 시각이 되는 순간부터는 닫힌 것으로 본다
    public boolean isOpenAt(LocalDateTime now) {
        LocalTime time = now.toLocalTime();
        return !isClosedOn(now.toLocalDate()) && !time.isBefore(openTime) && time.isBefore(closeTime);
    }

    public boolean isClosedOn(LocalDate date) {
        return closedDays.contains(date.getDayOfWeek()) || holidays.contains(date);
    }

    // 사장님이 탈퇴한 가게 (Store.closeForGood)
    public boolean closedForGood() {
        return closedDays.size() == DayOfWeek.values().length;
    }

    // 닫혀 있을 때 언제 여는지. 예: "준비 중, 11:00 오픈", "오늘 휴무, 수요일 11:00 오픈"
    public String nextOpening(LocalDateTime now) {
        if (closedForGood()) return "예약을 받지 않는 가게";
        LocalDate today = now.toLocalDate();
        LocalDate day = now.toLocalTime().isBefore(openTime) ? today : today.plusDays(1);
        while (isClosedOn(day)) day = day.plusDays(1); // 매일 쉬는 가게는 위에서 걸러 반드시 끝난다
        String when = day.equals(today) ? "" : day.equals(today.plusDays(1)) ? "내일 "
                : !day.isBefore(today.plusDays(7)) ? day.getMonthValue() + "월 " + day.getDayOfMonth() + "일 " // 요일만 쓰면 이번 주로 오해한다
                : day.getDayOfWeek().getDisplayName(TextStyle.FULL, Locale.KOREAN) + " ";
        return (isClosedOn(today) ? "오늘 휴무, " : "준비 중, ") + when + openTime + " 오픈";
    }

    // 예: "월, 화"
    public String closedDayNames() {
        return closedDays.stream().map(day -> day.getDisplayName(TextStyle.SHORT, Locale.KOREAN)).collect(Collectors.joining(", "));
    }

    public LocalDateTime bookingOpensAt(LocalDate slotDate) {
        return Store.bookingOpensAt(slotDate, bookingOpenDaysBefore, bookingOpenTime);
    }
}

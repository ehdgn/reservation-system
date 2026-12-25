package com.reservation.slot;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;

import com.reservation.global.entity.BaseTimeEntity;
import com.reservation.store.Store;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

// 예약된 인원은 저장하지 않는다 (정규화). 유효 예약의 party_size 합계로 계산 — PLAN.md 5장
@Entity
@Table(name = "time_slots")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class TimeSlot extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "store_id")
    private Store store;

    @Column(nullable = false)
    private LocalDate slotDate;

    @Column(nullable = false)
    private LocalTime startTime;

    @Column(nullable = false)
    private int capacity;

    public TimeSlot(Store store, LocalDate slotDate, LocalTime startTime, int capacity) {

        if (store == null) throw new NullPointerException("가게는 null값 일 수 없습니다.");
        if (slotDate == null) throw new NullPointerException("날짜는 null값 일 수 없습니다.");
        if (startTime == null) throw new NullPointerException("시작 시간은 null값 일 수 없습니다.");
        if (capacity <= 0) throw new IllegalArgumentException("정원은 0보다 커야 합니다: " + capacity);

        this.store = store;
        this.slotDate = slotDate;
        this.startTime = startTime;
        this.capacity = capacity;
    }

    public LocalDateTime startsAt() {
        return slotDate.atTime(startTime);
    }

    // 화면에 "19:30까지"로 보여준다
    public LocalTime endTime() {
        return startTime.plusMinutes(store.getStayMinutes());
    }

    // 이 시간에 온 손님이 앉아 있는 마지막 분 (18:00에 와서 90분 이용 → 19:29. 19:30에는 자리가 비어 있다)
    public LocalTime lastSeatedMinute() {
        return minuteOfDay(minuteOfDay(startTime) + store.getStayMinutes() - 1);
    }

    // 이 시간이 되었을 때 아직 앉아 있을 수 있는 가장 이른 손님의 시작 시각 (19:00, 90분 이용 → 17:31)
    public LocalTime earliestStillSeated() {
        return minuteOfDay(minuteOfDay(startTime) - store.getStayMinutes() + 1);
    }

    // 두 시간대의 이용 시간이 겹치나. 가게가 달라도 된다 (가게마다 이용 시간이 다르므로 각자의 것으로 본다)
    public boolean overlaps(TimeSlot other) {
        return slotDate.equals(other.slotDate) && !startTime.isAfter(other.lastSeatedMinute()) && !other.startTime.isAfter(lastSeatedMinute());
    }

    // LocalTime에 분을 더하고 빼면 자정을 넘을 때 반대쪽으로 돌아가므로 그날 안으로 자른다
    private static LocalTime minuteOfDay(int minute) {
        return LocalTime.ofSecondOfDay(Math.clamp(minute, 0, 24 * 60 - 1) * 60L);
    }

    private static int minuteOfDay(LocalTime time) {
        return time.toSecondOfDay() / 60;
    }

    // "현재 유효 예약 인원보다 작게 못 줄임"은 DB를 봐야 알 수 있어 서비스가 슬롯 락 안에서 확인한다. 여기서는 절대 규칙만
    public void changeCapacity(int capacity) {
        if (capacity <= 0) throw new IllegalArgumentException("정원은 0보다 커야 합니다: " + capacity);
        this.capacity = capacity;
    }
}

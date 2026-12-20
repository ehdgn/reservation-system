package com.reservation.store;

import java.time.LocalTime;

import com.reservation.global.entity.BaseTimeEntity;
import com.reservation.member.Member;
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
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "stores")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Store extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "owner_id")
    private Member owner;

    @Column(nullable = false)
    private String name;

    @Column(nullable = false)
    private String address;

    @Column(nullable = false)
    private String phone;

    @Column(nullable = false)
    private LocalTime openTime;

    @Column(nullable = false)
    private LocalTime closeTime;

    @Column(nullable = false)
    private int slotIntervalMinutes;

    @Column(nullable = false)
    private int defaultCapacity;

    @Column(nullable = false)
    private int maxPartySize;

    @Column(nullable = false)
    private int depositPerPerson;

    // 슬롯의 예약 오픈 시점 = (slot_date - bookingOpenDaysBefore)일의 bookingOpenTime. 저장하지 않고 계산
    @Column(nullable = false)
    private int bookingOpenDaysBefore;

    @Column(nullable = false)
    private LocalTime bookingOpenTime;

    @Builder
    private Store(
            Member owner,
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
        this.owner = owner;
        this.name = name;
        this.address = address;
        this.phone = phone;
        this.openTime = openTime;
        this.closeTime = closeTime;
        this.slotIntervalMinutes = slotIntervalMinutes;
        this.defaultCapacity = defaultCapacity;
        this.maxPartySize = maxPartySize;
        this.depositPerPerson = depositPerPerson;
        this.bookingOpenDaysBefore = bookingOpenDaysBefore;
        this.bookingOpenTime = bookingOpenTime;
    }
}

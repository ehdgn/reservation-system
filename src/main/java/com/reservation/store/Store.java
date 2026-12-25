package com.reservation.store;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import com.reservation.global.entity.BaseTimeEntity;
import com.reservation.member.Member;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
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
import org.hibernate.annotations.BatchSize;
import org.hibernate.annotations.Formula;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "stores")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Store extends BaseTimeEntity {

    // 29~31일은 없는 달이 있어 고를 수 없게 한다
    static final int MAX_BOOKING_OPEN_DAY = 28;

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

    // 손님 한 팀의 이용 시간. 예약은 시작 시각부터 이 시간만큼 자리를 차지한다 (SlotService.remaining).
    // 바꾸면 이미 받은 예약끼리 겹쳐 정원을 넘을 수 있어, 등록한 뒤에는 바꾸지 않는다
    @Column(nullable = false)
    private int stayMinutes;

    @Column(nullable = false)
    private int defaultCapacity;

    @Column(nullable = false)
    private int maxPartySize;

    @Column(nullable = false)
    private int depositPerPerson;

    // 매달 이 날 bookingOpenTime에 다음 달 예약이 모두 열린다. 슬롯마다 저장하지 않고 계산한다 (bookingOpensAt)
    @Column(nullable = false)
    private int bookingOpenDay;

    @Column(nullable = false)
    private LocalTime bookingOpenTime;

    // 식당 목록과 인기 순위에 보일지. 체험 사장님의 예시 가게는 숨긴다 (DemoData)
    @Column(nullable = false)
    private boolean listed = true;

    // 매주 쉬는 요일. 가게 목록에서 가게마다 조회하지 않고 한 번에 가져온다
    // (컬렉션을 fetch join하면 페이지 나누기를 DB가 아니라 메모리에서 하게 되어 @BatchSize를 쓴다)
    @ElementCollection
    @CollectionTable(name = "store_closed_days", joinColumns = @JoinColumn(name = "store_id"))
    @Column(name = "day_of_week", nullable = false)
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @BatchSize(size = 50)
    private Set<DayOfWeek> closedDays = new HashSet<>();

    // 쉬기로 한 날짜. 추가와 삭제는 StoreRepository의 쿼리로 한다 (같은 날짜를 동시에 두 번 넣어도 오류가 나지 않게)
    @ElementCollection
    @CollectionTable(name = "store_holidays", joinColumns = @JoinColumn(name = "store_id"))
    @Column(name = "holiday_date", nullable = false)
    @BatchSize(size = 50)
    private Set<LocalDate> holidays = new HashSet<>();

    // 로고 번호. 로고가 없으면 null. 로고 파일(store_logos.content)은 읽지 않고, 가게를 읽는 쿼리 하나로 함께 가져온다
    @Formula("(select p.id from store_logos p where p.store_id = {alias}.id)")
    private Long logoId;

    @Builder
    private Store(
            Member owner,
            String name,
            String address,
            String phone,
            LocalTime openTime,
            LocalTime closeTime,
            int slotIntervalMinutes,
            Integer stayMinutes,
            int defaultCapacity,
            int maxPartySize,
            int depositPerPerson,
            int bookingOpenDay,
            LocalTime bookingOpenTime,
            Set<DayOfWeek> closedDays
    ) {
        // 엔티티의 불변식: 어떤 경로로 만들든 깨지면 안 되는 규칙만. 사용자 입력 검증은 요청 DTO에서 따로 한다
        Objects.requireNonNull(owner, "사장님은 필수입니다");
        Objects.requireNonNull(name, "가게 이름은 필수입니다");
        Objects.requireNonNull(openTime, "영업 시작 시각은 필수입니다");
        Objects.requireNonNull(closeTime, "영업 종료 시각은 필수입니다");
        Objects.requireNonNull(bookingOpenTime, "예약 오픈 시각은 필수입니다");
        // shortcut: 자정을 넘겨 영업하는 가게(예: 18:00~02:00)는 지원하지 않는다. 필요해지면 종료 시각에 "다음 날" 개념을 추가
        if (!openTime.isBefore(closeTime)) throw new IllegalArgumentException("영업 시작은 종료보다 빨라야 합니다: " + openTime + "~" + closeTime);
        if (slotIntervalMinutes <= 0) throw new IllegalArgumentException("슬롯 간격은 0보다 커야 합니다: " + slotIntervalMinutes);
        if (stayMinutes != null && stayMinutes <= 0) throw new IllegalArgumentException("이용 시간은 0보다 커야 합니다: " + stayMinutes);
        if (defaultCapacity <= 0) throw new IllegalArgumentException("기본 정원은 0보다 커야 합니다: " + defaultCapacity);
        if (maxPartySize <= 0) throw new IllegalArgumentException("최대 인원은 0보다 커야 합니다: " + maxPartySize);
        if (bookingOpenDay < 1 || bookingOpenDay > MAX_BOOKING_OPEN_DAY) throw new IllegalArgumentException("예약 여는 날은 1~" + MAX_BOOKING_OPEN_DAY + "일이어야 합니다: " + bookingOpenDay);

        this.owner = owner;
        this.name = name;
        this.address = address;
        this.phone = phone;
        this.openTime = openTime;
        this.closeTime = closeTime;
        this.slotIntervalMinutes = slotIntervalMinutes;
        this.stayMinutes = stayMinutes == null ? slotIntervalMinutes : stayMinutes;
        this.defaultCapacity = defaultCapacity;
        this.maxPartySize = maxPartySize;
        this.depositPerPerson = depositPerPerson;
        this.bookingOpenDay = bookingOpenDay;
        this.bookingOpenTime = bookingOpenTime;
        if (closedDays != null) changeClosedDays(closedDays);
    }

    // 이미 받은 예약은 건드리지 않는다. 손님의 돈이 걸려 있어 사장님이 보고 직접 취소한다
    public void changeClosedDays(Set<DayOfWeek> days) {
        if (days.size() >= DayOfWeek.values().length) throw new IllegalArgumentException("매일 쉴 수는 없습니다");
        closedDays.retainAll(days);
        closedDays.addAll(days);
    }

    public void unlist() {
        listed = false;
    }

    // 사장님이 탈퇴한 가게. 지난 예약이 가리키고 있어 지우지 않고, 매일 쉬게 해서 새 예약을 받지 않는다
    public void closeForGood() {
        listed = false;
        closedDays.addAll(Set.of(DayOfWeek.values()));
    }

    public boolean isClosedOn(LocalDate date) {
        return closedDays.contains(date.getDayOfWeek()) || holidays.contains(date);
    }

    public void changeInfo(String name, String address, String phone) {
        this.name = Objects.requireNonNull(name, "가게 이름은 필수입니다");
        this.address = address;
        this.phone = phone;
    }

    // 이 날짜 슬롯의 예약 오픈 시각 = 방문하는 달의 바로 앞 달, 예약 여는 날. 저장하지 않고 계산한다 (정규화). 몰림 테스트의 기준 시각
    public LocalDateTime bookingOpensAt(LocalDate slotDate) {
        return bookingOpensAt(slotDate, bookingOpenDay, bookingOpenTime);
    }

    // 지금부터 가장 가까운 오픈. 대기열이 그 직전에 입장을 멈춘다 (queue.lua)
    public LocalDateTime nextBookingOpening(LocalDateTime now) {
        LocalDateTime thisMonth = bookingOpensAt(now.toLocalDate().plusMonths(1));
        return now.isAfter(thisMonth) ? bookingOpensAt(now.toLocalDate().plusMonths(2)) : thisMonth;
    }

    // 화면(StoreResponse)도 같은 계산을 쓴다
    static LocalDateTime bookingOpensAt(LocalDate slotDate, int openDay, LocalTime openTime) {
        return slotDate.minusMonths(1).withDayOfMonth(openDay).atTime(openTime);
    }

    // 영업 시작부터 간격마다 슬롯을 만들되, 손님이 영업 종료 전에 나가는 것만 (11:00~22:00, 60분 간격, 90분 이용 → 11:00 ... 20:00).
    // LocalTime에 분을 더하면 자정을 넘을 때 00:30처럼 되돌아가 반복이 끝나지 않을 수 있어, "하루 중 몇 분째"인 정수로 계산한다
    public List<LocalTime> slotStartTimes() {
        int open = openTime.toSecondOfDay() / 60;
        int close = closeTime.toSecondOfDay() / 60;
        List<LocalTime> starts = new ArrayList<>();
        for (int start = open; start + stayMinutes <= close; start += slotIntervalMinutes) {
            starts.add(LocalTime.ofSecondOfDay(start * 60L));
        }
        return starts;
    }
}

package com.reservation.demo;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import com.reservation.global.error.BusinessException;
import com.reservation.global.error.ErrorCode;
import com.reservation.member.Member;
import com.reservation.member.MemberRepository;
import com.reservation.member.MemberService;
import com.reservation.member.Role;
import com.reservation.member.SignUpRequest;
import com.reservation.reservation.Reservation;
import com.reservation.reservation.ReservationRepository;
import com.reservation.reservation.ReservationStatus;
import com.reservation.slot.CreateSlotsRequest;
import com.reservation.slot.SlotService;
import com.reservation.slot.TimeSlot;
import com.reservation.slot.TimeSlotRepository;
import com.reservation.store.CreateStoreRequest;
import com.reservation.store.Store;
import com.reservation.store.StoreRepository;
import com.reservation.store.StoreResponse;
import com.reservation.store.StoreService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

// 데모 사이트가 비어 보이지 않게 예시 식당과 시간대를 채운다. DEMO_DATA=true일 때만 동작한다.
// SQL 파일로 한 번 넣으면 날짜가 지나 예약할 시간이 사라지므로, 켤 때와 매시간 확인해 모자란 만큼만 더한다.
// 표에 직접 쓰지 않고 사장님이 쓰는 서비스를 그대로 불러 같은 규칙을 지킨다.
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "demo.data", havingValue = "true")
public class DemoData {

    static final String OWNER_EMAIL = "demo-owner@example.com";

    // 인기 순위가 같으면 나중에 만든 가게가 먼저 나온다. 홈에 보일 네 곳을 뒤에 둔다
    static final List<CreateStoreRequest> STORES = List.of(
            store("구름 칼국수", "서울 종로구 계동", 1, "11:00", "21:00", 60, 60, 24, 6, 3_000, 5, "09:00", DayOfWeek.MONDAY),
            store("달빛 포차", "서울 중구 을지로3가", 2, "17:00", "23:00", 60, 120, 30, 8, 5_000, 15, "12:00", DayOfWeek.SUNDAY),
            store("참깨 비빔밥", "서울 종로구 통인동", 3, "10:30", "20:30", 60, 60, 20, 4, 3_000, 1, "10:00", DayOfWeek.SUNDAY),
            store("연기 화로구이", "서울 영등포구 문래동3가", 4, "16:00", "23:00", 60, 120, 28, 8, 10_000, 20, "11:00"),
            store("반달 만두", "서울 종로구 익선동", 5, "11:00", "21:00", 60, 60, 16, 4, 3_000, 1, "10:00", DayOfWeek.WEDNESDAY),
            store("모퉁이 파스타", "서울 용산구 용산동2가", 6, "11:30", "22:00", 90, 90, 18, 6, 10_000, 10, "10:00", DayOfWeek.MONDAY, DayOfWeek.TUESDAY),
            store("하루 솥밥", "서울 마포구 연남동", 7, "11:30", "21:30", 30, 90, 14, 4, 5_000, 25, "18:00", DayOfWeek.MONDAY),
            // 자리가 적고 예약이 가장 늦게 열려, 오픈을 기다리는 화면을 거의 언제나 볼 수 있다
            store("고래 초밥", "서울 송파구 잠실동", 8, "12:00", "22:00", 120, 120, 8, 4, 30_000, 28, "20:00", DayOfWeek.TUESDAY));

    // 체험 사장님이 받는 가게. 예약이 늘 열려 있어 손님 화면에서도 바로 써 볼 수 있다
    static final CreateStoreRequest TRIAL_STORE =
            store("온기 국수", "서울 성동구 성수동2가", 9, "11:00", "22:00", 30, 90, 8, 4, 5_000, 1, "00:00");

    // 가게마다 쓸 로고 (src/main/resources/demo). 원본 그림은 docs/logos
    static final Map<String, String> LOGOS = Map.of("구름 칼국수", "kalguksu", "달빛 포차", "pocha", "참깨 비빔밥", "bibimbap",
            "연기 화로구이", "hwaro", "반달 만두", "mandu", "모퉁이 파스타", "pasta", "하루 솥밥", "sotbap", "고래 초밥", "sushi", "온기 국수", "guksu");
    private static final int TRIAL_DAYS = 7; // 체험 계정마다 쌓이므로 적게 만든다

    private static final List<String> GUESTS = List.of("김민지", "이준호", "박서연", "최도윤", "정하은");

    // 며칠 뒤, 몇 시, 누가(GUESTS의 순서), 몇 명
    private record Visit(int day, int hour, int guest, int partySize) {
    }

    private static final List<Visit> VISITS = List.of(
            // 노쇼는 시작한 뒤에만 처리할 수 있다. 몇 시에 체험하든 눌러 볼 수 있게 어제 예약을 둔다
            new Visit(-1, 18, 0, 2), new Visit(-1, 18, 1, 4),
            new Visit(0, 12, 2, 2), new Visit(0, 18, 3, 4), new Visit(0, 18, 4, 2),
            // 18시는 정원 8명이 꽉 차 있고, 이용 시간(90분)이 겹치는 17시부터 19시까지 함께 마감이다. 손님 화면에서 빈자리 알림을 신청하고, 여기서 취소하면 알림이 간다
            new Visit(1, 12, 1, 2), new Visit(1, 18, 0, 2), new Visit(1, 18, 2, 4), new Visit(1, 18, 3, 2), new Visit(1, 20, 4, 3));

    private final MemberRepository memberRepository;
    private final MemberService memberService;
    private final StoreService storeService;
    private final StoreRepository storeRepository;
    private final SlotService slotService;
    private final TimeSlotRepository timeSlotRepository;
    private final ReservationRepository reservationRepository;
    private final TransactionTemplate transaction;
    private final Clock clock;

    // 앱이 켜진 직후 한 번, 그 뒤 매시간. 실패해도 앱은 멈추지 않고, 스프링이 ERROR 로그를 남긴 뒤 다음 시간에 다시 한다
    @Scheduled(fixedDelay = 1, timeUnit = TimeUnit.HOURS)
    public void fill() {
        Long ownerId = member(OWNER_EMAIL, "예시 사장님", Role.OWNER).getId();
        guests(); // 체험 사장님 둘이 처음에 동시에 들어와도 손님을 두 번 만들지 않게 미리 만든다

        // 서버가 여러 대면 같은 순간에 켜질 수 있다. 사장님 행을 잠가 한 대씩 채우게 하고, 뒤에 온 서버는 채워진 것을 보고 지나간다
        transaction.executeWithoutResult(tx -> {
            memberRepository.findByIdForUpdate(ownerId).orElseThrow();
            Set<String> existing = storeService.listByOwner(ownerId).stream().map(StoreResponse::name).collect(Collectors.toSet());
            STORES.stream().filter(store -> !existing.contains(store.name())).forEach(store -> storeService.create(ownerId, store));
            storeService.listByOwner(ownerId).stream().filter(store -> store.logoUrl() == null).forEach(store -> addLogo(ownerId, store));

            LocalDate today = LocalDate.now(clock);
            CreateSlotsRequest days = new CreateSlotsRequest(today, today.plusMonths(1).with(TemporalAdjusters.lastDayOfMonth()));
            int created = storeService.listByOwner(ownerId).stream()
                    .mapToInt(store -> slotService.createSlots(ownerId, store.id(), days)).sum();
            if (created > 0) log.info("예시 식당의 시간대 {}개를 추가했습니다", created);
        });
    }

    // 예약이 들어와 있는 가게를 체험 사장님에게 준다. 가게가 이미 있으면 아무것도 하지 않는다
    @Transactional
    public void giveStore(Long ownerId) {
        memberRepository.findByIdForUpdate(ownerId).orElseThrow(); // 같은 사람이 동시에 두 번 불러도 가게는 하나
        if (!storeService.listByOwner(ownerId).isEmpty()) return;

        LocalDateTime now = LocalDateTime.now(clock);
        LocalDate today = now.toLocalDate();
        StoreResponse created = storeService.create(ownerId, TRIAL_STORE);
        addLogo(ownerId, created);
        Long storeId = created.id();
        Store store = storeRepository.findById(storeId).orElseThrow();
        store.unlist();
        slotService.createSlots(ownerId, storeId, new CreateSlotsRequest(today, today.plusDays(TRIAL_DAYS)));
        // 지난 날짜의 시간대는 서비스가 막으므로 직접 넣는다
        timeSlotRepository.save(new TimeSlot(store, today.minusDays(1), LocalTime.of(18, 0), store.getDefaultCapacity()));

        Map<LocalDateTime, TimeSlot> slots = timeSlotRepository
                .findByStoreIdAndSlotDateBetween(storeId, today.minusDays(1), today.plusDays(1)).stream()
                .collect(Collectors.toMap(TimeSlot::startsAt, slot -> slot));
        List<Member> guests = guests();
        // 결제하지 않은 확정과 지난 시간의 예약은 진짜 서비스에 있으면 안 되므로 ReservationService에 만들지 않고 여기서 넣는다.
        // 방금 만든 가게라 다른 예약과 겹칠 일이 없어 락도 필요 없다. 결제가 없으니 취소해도 카카오페이를 부르지 않는다
        List<Reservation> reservations = VISITS.stream().map(visit -> {
            TimeSlot slot = slots.get(today.plusDays(visit.day()).atTime(visit.hour(), 0));
            return Reservation.hold(guests.get(visit.guest()), slot, visit.partySize(), bookedAt(slot, now));
        }).toList();
        reservationRepository.saveAll(reservations);
        reservations.forEach(r -> reservationRepository.changeStatus(r.getId(), ReservationStatus.HOLD, ReservationStatus.CONFIRMED,
                null, bookedAt(r.getTimeSlot(), now)));
    }

    private void addLogo(Long ownerId, StoreResponse store) {
        try (InputStream logo = DemoData.class.getResourceAsStream("/demo/" + LOGOS.get(store.name()) + ".jpg")) {
            storeService.changeLogo(ownerId, store.id(), logo.readAllBytes());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // 이미 시작한 시간은 하루 전에 예약한 것으로 한다
    private static LocalDateTime bookedAt(TimeSlot slot, LocalDateTime now) {
        return now.isBefore(slot.startsAt()) ? now : slot.startsAt().minusDays(1);
    }

    private List<Member> guests() {
        return GUESTS.stream().map(name -> member("demo-guest-%d@example.com".formatted(GUESTS.indexOf(name) + 1), name, Role.CUSTOMER)).toList();
    }

    // 비밀번호는 아무도 모르는 값이라 이 계정으로 로그인할 수 없다. 방문자가 예시 식당을 바꾸지 못하게 한다
    private Member member(String email, String name, Role role) {
        return memberRepository.findByEmail(email).orElseGet(() -> {
            try {
                memberService.signUp(new SignUpRequest(email, UUID.randomUUID().toString(), name, "010-0000-0000", role));
            } catch (BusinessException e) {
                if (e.getErrorCode() != ErrorCode.EMAIL_DUPLICATED) throw e;
                log.info("다른 서버가 방금 만든 예시 회원을 씁니다: {}", email);
            }
            return memberRepository.findByEmail(email).orElseThrow();
        });
    }

    private static CreateStoreRequest store(String name, String address, int number, String open, String close, int interval, int stay, int capacity,
                                            int maxPartySize, int deposit, int bookingOpenDay, String bookingOpen, DayOfWeek... closed) {
        return new CreateStoreRequest(name, address, "02-000-%04d".formatted(number), LocalTime.parse(open), LocalTime.parse(close),
                interval, stay, capacity, maxPartySize, deposit, bookingOpenDay, LocalTime.parse(bookingOpen), Set.of(closed));
    }
}

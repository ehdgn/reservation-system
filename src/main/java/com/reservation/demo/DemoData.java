package com.reservation.demo;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import com.reservation.member.Member;
import com.reservation.member.MemberRepository;
import com.reservation.member.MemberService;
import com.reservation.member.Role;
import com.reservation.member.SignUpRequest;
import com.reservation.slot.CreateSlotsRequest;
import com.reservation.slot.SlotService;
import com.reservation.store.CreateStoreRequest;
import com.reservation.store.StoreResponse;
import com.reservation.store.StoreService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

// 데모 사이트가 비어 보이지 않게 예시 식당과 시간대를 채운다. DEMO_DATA=true일 때만 동작한다.
// SQL 파일로 한 번 넣으면 날짜가 지나 예약할 시간이 사라지므로, 켤 때와 매시간 확인해 모자란 만큼만 더한다.
// 표에 직접 쓰지 않고 사장님이 쓰는 서비스를 그대로 불러 같은 규칙을 지킨다.
// shortcut: 서버 여러 대가 처음에 동시에 켜지면 같은 식당이 두 번 생길 수 있다. 서버를 늘리면 한 대만 켜 둔다
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "demo.data", havingValue = "true")
public class DemoData {

    static final String OWNER_EMAIL = "demo-owner@example.com";
    static final int DAYS_AHEAD = 30; // 시간대 만들기는 한 번에 31일까지 (오늘 포함)

    // 인기 순위가 같으면 나중에 만든 가게가 먼저 나온다. 홈에 보일 네 곳을 뒤에 둔다
    static final List<CreateStoreRequest> STORES = List.of(
            store("구름 칼국수", "서울 종로구 계동", 1, "11:00", "21:00", 60, 24, 6, 3_000, 7, "09:00", DayOfWeek.MONDAY),
            store("달빛 포차", "서울 중구 을지로3가", 2, "17:00", "23:00", 60, 30, 8, 5_000, 14, "12:00", DayOfWeek.SUNDAY),
            store("참깨 비빔밥", "서울 종로구 통인동", 3, "10:30", "20:30", 60, 20, 4, 3_000, 7, "10:00", DayOfWeek.SUNDAY),
            store("연기 화로구이", "서울 영등포구 문래동3가", 4, "16:00", "23:00", 60, 28, 8, 10_000, 14, "11:00"),
            store("반달 만두", "서울 종로구 익선동", 5, "11:00", "21:00", 60, 16, 4, 3_000, 7, "10:00", DayOfWeek.WEDNESDAY),
            store("모퉁이 파스타", "서울 용산구 용산동2가", 6, "11:30", "22:00", 90, 18, 6, 10_000, 14, "10:00", DayOfWeek.MONDAY, DayOfWeek.TUESDAY),
            store("하루 솥밥", "서울 마포구 연남동", 7, "11:30", "21:30", 60, 14, 4, 5_000, 10, "18:00", DayOfWeek.MONDAY),
            // 자리가 적고 예약이 저녁에 열려, 오픈을 기다리는 화면을 낮에도 볼 수 있다
            store("고래 초밥", "서울 송파구 잠실동", 8, "12:00", "22:00", 120, 8, 4, 30_000, 14, "20:00", DayOfWeek.TUESDAY));

    private final MemberRepository memberRepository;
    private final MemberService memberService;
    private final StoreService storeService;
    private final SlotService slotService;
    private final Clock clock;

    // 앱이 켜진 직후 한 번, 그 뒤 매시간. 실패해도 앱은 멈추지 않고, 스프링이 ERROR 로그를 남긴 뒤 다음 시간에 다시 한다
    @Scheduled(fixedDelay = 1, timeUnit = TimeUnit.HOURS)
    public void fill() {
        Long ownerId = memberRepository.findByEmail(OWNER_EMAIL).map(Member::getId).orElseGet(this::createOwner);

        Set<String> existing = storeService.listByOwner(ownerId).stream().map(StoreResponse::name).collect(Collectors.toSet());
        STORES.stream().filter(store -> !existing.contains(store.name())).forEach(store -> storeService.create(ownerId, store));

        LocalDate today = LocalDate.now(clock);
        CreateSlotsRequest days = new CreateSlotsRequest(today, today.plusDays(DAYS_AHEAD));
        int created = storeService.listByOwner(ownerId).stream()
                .mapToInt(store -> slotService.createSlots(ownerId, store.id(), days)).sum();
        if (created > 0) log.info("예시 식당의 시간대 {}개를 추가했습니다", created);
    }

    // 비밀번호는 아무도 모르는 값이라 이 계정으로 로그인할 수 없다. 방문자가 예시 식당을 바꾸지 못하게 한다
    private Long createOwner() {
        return memberService.signUp(new SignUpRequest(OWNER_EMAIL, UUID.randomUUID().toString(), "예시 사장님", "010-0000-0000", Role.OWNER)).id();
    }

    private static CreateStoreRequest store(String name, String address, int number, String open, String close, int interval, int capacity,
                                            int maxPartySize, int deposit, int openDaysBefore, String bookingOpen, DayOfWeek... closed) {
        return new CreateStoreRequest(name, address, "02-000-%04d".formatted(number), LocalTime.parse(open), LocalTime.parse(close),
                interval, capacity, maxPartySize, deposit, openDaysBefore, LocalTime.parse(bookingOpen), Set.of(closed));
    }
}

package com.reservation.view;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import com.reservation.global.security.LoginMember;
import com.reservation.global.web.PageResponse;
import com.reservation.member.MemberService;
import com.reservation.notice.NoticeService;
import com.reservation.payment.PaymentRepository.Refund;
import com.reservation.payment.PaymentService;
import com.reservation.payment.RefundDeskService;
import com.reservation.payment.RefundPolicy;
import com.reservation.reservation.ReservationResponse;
import com.reservation.reservation.ReservationService;
import com.reservation.reservation.ReservationStatus;
import com.reservation.reservation.StoreReservationResponse;
import com.reservation.slot.SlotService;
import com.reservation.store.StoreResponse;
import com.reservation.store.StoreService;
import com.reservation.vacancy.VacancyWatchResponse;
import com.reservation.vacancy.VacancyWatchService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;

// 화면은 읽기만 한다. 예약·취소 같은 쓰기는 화면의 JS가 REST API를 부른다 → 검증과 권한 확인이 API 한 곳에만 있다
@Controller
public class PageController {

    private static final int PAGE_SIZE = 20;
    private static final int HOME_STORES = 4;

    private final StoreService storeService;
    private final SlotService slotService;
    private final ReservationService reservationService;
    private final PaymentService paymentService;
    private final RefundDeskService refundDeskService;
    private final MemberService memberService;
    private final NoticeService noticeService;
    private final VacancyWatchService vacancyWatchService;
    private final Clock clock;
    private final Duration passTtl;

    public PageController(StoreService storeService, SlotService slotService, ReservationService reservationService,
                          PaymentService paymentService, RefundDeskService refundDeskService, MemberService memberService, NoticeService noticeService,
                          VacancyWatchService vacancyWatchService, Clock clock, @Value("${queue.pass-ttl}") Duration passTtl) {
        this.storeService = storeService;
        this.slotService = slotService;
        this.reservationService = reservationService;
        this.paymentService = paymentService;
        this.refundDeskService = refundDeskService;
        this.memberService = memberService;
        this.noticeService = noticeService;
        this.vacancyWatchService = vacancyWatchService;
        this.clock = clock;
        this.passTtl = passTtl;
    }

    @GetMapping("/")
    public String home(Model model) {
        model.addAttribute("stores", storeService.popular(HOME_STORES));
        model.addAttribute("now", LocalDateTime.now(clock));
        return "home";
    }

    @GetMapping("/stores")
    public String stores(@RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "0") int page, Model model) {
        model.addAttribute("q", q.strip());
        model.addAttribute("stores", storeService.list(q, latest(page)));
        model.addAttribute("now", LocalDateTime.now(clock));
        return "stores";
    }

    @GetMapping("/login")
    public String login(@AuthenticationPrincipal LoginMember loginMember) {
        return loginMember == null ? "login" : "redirect:/";
    }

    @GetMapping("/signup")
    public String signup(@AuthenticationPrincipal LoginMember loginMember) {
        return loginMember == null ? "signup" : "redirect:/";
    }

    // 메일로 받은 링크도 이 화면이다. # 뒤의 값은 화면의 JS만 볼 수 있다
    @GetMapping("/password-reset")
    public String passwordReset() {
        return "password-reset";
    }

    @GetMapping("/account")
    public String account(@AuthenticationPrincipal LoginMember loginMember, Model model) {
        model.addAttribute("member", loginMember);
        model.addAttribute("phone", memberService.phone(loginMember.getId()));
        return "account";
    }

    @GetMapping("/stores/{storeId}")
    public String store(@AuthenticationPrincipal LoginMember loginMember, @PathVariable Long storeId,
                        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date, Model model) {
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDate today = now.toLocalDate();
        LocalDate selected = date == null ? today : date;
        StoreResponse store = storeService.get(storeId);
        LocalDateTime opensAt = store.bookingOpensAt(selected);

        model.addAttribute("store", store);
        model.addAttribute("date", selected);
        // 예약은 달마다 열리므로 날짜도 이번 달과 다음 달로 나눠 보여준다. 아직 안 열린 다음 달도 언제 열리는지 볼 수 있게 한다
        LocalDate nextMonth = today.plusMonths(1).withDayOfMonth(1);
        LocalDate firstDay = selected.isBefore(nextMonth) ? today : nextMonth;
        model.addAttribute("months", List.of(today, nextMonth));
        model.addAttribute("days", firstDay.datesUntil(firstDay.plusMonths(1).withDayOfMonth(1)).toList());
        model.addAttribute("now", now);
        // 쉬는 날과 이미 시작한 시간은 예약할 수 없으니 보여주지 않는다
        model.addAttribute("slots", store.isClosedOn(selected) ? List.of() : slotService.listByDate(storeId, selected).stream()
                .filter(s -> now.isBefore(selected.atTime(s.startTime())))
                .toList());
        model.addAttribute("opensAt", opensAt);
        // 오픈 직전에는 대기열이 줄만 세운다 (queue.lua). 그보다 일찍 줄을 서면 바로 입장해 버리고 입장권이 오픈 전에 만료된다
        model.addAttribute("opensAtMillis", millis(opensAt));
        model.addAttribute("lineOpensAtMillis", millis(opensAt.minus(passTtl).plusSeconds(1)));
        model.addAttribute("serverNow", clock.millis());
        // 슬롯 번호 → 빈자리 알림을 신청한 인원
        model.addAttribute("watching", loginMember == null ? Map.of() : vacancyWatchService.mine(loginMember.getId()).stream()
                .collect(Collectors.toMap(VacancyWatchResponse::slotId, VacancyWatchResponse::partySize)));
        addRestriction(loginMember, model);
        return "store";
    }

    @GetMapping("/reservations")
    public String myReservations(@AuthenticationPrincipal LoginMember loginMember,
                                 @RequestParam(defaultValue = "0") int page, Model model) {
        LocalDateTime now = LocalDateTime.now(clock);
        Page<ReservationResponse> reservations = reservationService.myReservations(loginMember.getId(), latest(page));
        Map<Long, Refund> refunds = paymentService.refunds(reservations.map(ReservationResponse::id).toList());
        // 다가오는 예약은 가까운 날부터 위에, 나머지는 최근에 예약한 순서 그대로 아래에. 한 쪽(20개) 안에서만 나눈다
        model.addAttribute("reservations", reservations);
        model.addAttribute("tickets", reservations.stream().map(r -> ReservationTicket.of(r, refunds.get(r.id()), now))
                .sorted(Comparator.comparing((ReservationTicket t) -> !t.upcoming())
                        .thenComparing(t -> t.upcoming() ? t.reservation().slotDate().atTime(t.reservation().startTime()) : LocalDateTime.MAX))
                .toList());
        model.addAttribute("serverNow", clock.millis());
        addRestriction(loginMember, model);
        return "reservations";
    }

    // 읽음 표시는 화면의 JS가 API로 한다
    @GetMapping("/notices")
    public String notices(@AuthenticationPrincipal LoginMember loginMember, @RequestParam(defaultValue = "0") int page, Model model) {
        model.addAttribute("notices", noticeService.list(loginMember.getId(), latest(page)));
        model.addAttribute("watches", vacancyWatchService.mine(loginMember.getId()));
        return "notices";
    }

    @GetMapping("/admin/refunds")
    public String refunds(@RequestParam(defaultValue = "0") int page, Model model) {
        model.addAttribute("refunds", refundDeskService.list(latest(page)));
        return "admin/refunds";
    }

    @GetMapping("/owner")
    public String ownerStores(@AuthenticationPrincipal LoginMember loginMember, Model model) {
        model.addAttribute("stores", storeService.listByOwner(loginMember.getId()));
        model.addAttribute("visits", reservationService.todayVisits(loginMember.getId()));
        model.addAttribute("today", LocalDate.now(clock));
        return "owner/stores";
    }

    @GetMapping("/owner/stores/new")
    public String newStore() {
        return "owner/store-new";
    }

    @GetMapping("/owner/stores/{storeId}")
    public String ownerStore(@AuthenticationPrincipal LoginMember loginMember, @PathVariable Long storeId,
                             @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date, Model model) {
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDate today = now.toLocalDate();
        LocalDate selected = date == null ? today : date;
        // 남의 가게면 여기서 403 (소유자 확인은 서비스)
        List<StoreReservationResponse> reservations = reservationService.storeReservations(loginMember.getId(), storeId, selected);

        model.addAttribute("store", storeService.get(storeId));
        model.addAttribute("date", selected);
        model.addAttribute("today", today);
        model.addAttribute("slots", slotService.listByDate(storeId, selected));
        model.addAttribute("reservationsBySlot", reservations.stream().collect(Collectors.groupingBy(StoreReservationResponse::slotId)));
        // 실제로 오는 손님만 센다 (결제 대기·취소·노쇼 제외)
        List<StoreReservationResponse> coming = reservations.stream()
                .filter(r -> r.status() == ReservationStatus.CONFIRMED || r.status() == ReservationStatus.VISITED).toList();
        model.addAttribute("teams", coming.size());
        model.addAttribute("guests", coming.stream().mapToInt(StoreReservationResponse::partySize).sum());
        model.addAttribute("now", now);
        model.addAttribute("nextMonthEnd", today.plusMonths(2).withDayOfMonth(1).minusDays(1));
        return "owner/store";
    }

    private void addRestriction(LoginMember loginMember, Model model) {
        if (loginMember != null) {
            model.addAttribute("restrictedUntil", memberService.activeRestriction(loginMember.getId()).orElse(null));
        }
    }

    private Pageable latest(int page) {
        return PageResponse.newestFirst(page, PAGE_SIZE);
    }

    private long millis(LocalDateTime time) {
        return time.atZone(clock.getZone()).toInstant().toEpochMilli();
    }

    // upcoming: 아직 갈 수 있고 취소할 수도 있는 예약. daysLeft: 방문까지 남은 날
    // refund: 지금 취소하면 돌려받는 금액. 취소 버튼을 누르기 전에 알려준다.
    // fullRefundUntil: 화면을 열어 둔 사이 이 시각이 지나면 refund가 틀린 값이 된다
    // returned: 이미 끝난 예약에서 돌려주는 돈 (없으면 null)
    record ReservationTicket(ReservationResponse reservation, boolean upcoming, long daysLeft, int refund, LocalDateTime fullRefundUntil,
                             Refund returned) {

        static ReservationTicket of(ReservationResponse r, Refund returned, LocalDateTime now) {
            LocalDateTime startsAt = r.slotDate().atTime(r.startTime());
            boolean upcoming = now.isBefore(startsAt)
                    && (r.status() == ReservationStatus.HOLD || r.status() == ReservationStatus.CONFIRMED);
            int refund = r.status() == ReservationStatus.CONFIRMED
                    ? RefundPolicy.refundAmount(r.depositAmount(), now, startsAt) : 0;
            return new ReservationTicket(r, upcoming, ChronoUnit.DAYS.between(now.toLocalDate(), r.slotDate()), refund, RefundPolicy.fullRefundUntil(startsAt), returned);
        }
    }
}

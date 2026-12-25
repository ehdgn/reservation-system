package com.reservation.reservation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;

import com.reservation.ApiTestSupport;
import com.reservation.ReservationInvariants;
import com.reservation.global.error.BusinessException;
import com.reservation.member.Member;
import com.reservation.member.MemberRepository;
import com.reservation.member.Role;
import com.reservation.payment.Payment;
import com.reservation.payment.PaymentRepository;
import com.reservation.slot.CreateSlotsRequest;
import com.reservation.slot.SlotResponse;
import com.reservation.slot.SlotService;
import com.reservation.store.CreateStoreRequest;
import com.reservation.store.StoreService;
import com.reservation.vacancy.VacancyWatchService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

// 1시간마다 예약을 받는데 손님은 더 오래 머문다. 앞 시간 손님이 아직 앉아 있는 자리를 다음 시간에 또 팔면 안 된다
class OverlappingStayTest extends ApiTestSupport {

    static final LocalDate DAY = LocalDate.of(2027, 3, 8);
    static final LocalDateTime BOOKED = LocalDateTime.of(2027, 3, 1, 12, 0);

    @Autowired ReservationService reservationService;
    @Autowired SlotService slotService;
    @Autowired StoreService storeService;
    @Autowired VacancyWatchService vacancyWatchService;
    @Autowired MemberRepository memberRepository;
    @Autowired PaymentRepository paymentRepository;
    @Autowired TransactionTemplate transaction;
    @Autowired ReservationRepository reservationRepository;

    long ownerId;
    long storeId;
    int customers;

    @BeforeEach
    void setUp() {
        clock.setNow(BOOKED);
        ownerId = memberRepository.save(new Member("owner@test.com", "hash", "사장님", "010-0000-0000", Role.OWNER)).getId();
    }

    @Test
    void guests_still_eating_keep_their_seats() {
        openStore("11:00", "22:00", 60, 90, 8);
        hold("18:00", 6);

        assertThat(remaining()).containsEntry("16:00", 8).containsEntry("17:00", 2).containsEntry("18:00", 2)
                .containsEntry("19:00", 2).containsEntry("20:00", 8);
        assertThatThrownBy(() -> hold("19:00", 3)).hasMessageContaining("SLOT_FULL");
        assertThatThrownBy(() -> hold("17:00", 3)).hasMessageContaining("SLOT_FULL"); // 18:30까지 머물러 18:00 손님과 겹친다
        hold("19:00", 2);
        hold("16:00", 6);
        ReservationInvariants.assertHold(jdbcTemplate, BOOKED);
    }

    // 17:00과 19:00 손님은 서로 겹치지 않지만, 18:00에 오면 둘 다와 겹친다. 둘을 더해서 빼면 안 되고 더 붐비는 순간을 봐야 한다
    @Test
    void only_the_busiest_moment_counts() {
        openStore("11:00", "22:00", 60, 90, 8);
        hold("17:00", 5);
        hold("19:00", 5);

        assertThat(remaining()).containsEntry("18:00", 3);
        hold("18:00", 3);
        ReservationInvariants.assertHold(jdbcTemplate, BOOKED);
    }

    @Test
    void visited_guests_keep_seats_and_no_shows_free_them() {
        openStore("11:00", "22:00", 60, 90, 8);
        long visited = hold("18:00", 5);
        long absent = hold("18:00", 3);
        jdbcTemplate.update("UPDATE reservations SET status = 'CONFIRMED'");
        clock.setNow(DAY.atTime(18, 10));

        reservationService.changeStatus(ownerId, visited, ReservationStatus.VISITED);
        assertThat(remaining()).containsEntry("19:00", 0);
        reservationService.changeStatus(ownerId, absent, ReservationStatus.NO_SHOW);
        assertThat(remaining()).containsEntry("19:00", 3).containsEntry("20:00", 8);
    }

    @Test
    void capacity_cannot_drop_below_people_still_seated() {
        openStore("11:00", "22:00", 60, 90, 8);
        hold("18:00", 5);

        assertThatThrownBy(() -> slotService.changeCapacity(ownerId, storeId, slot("19:00"), 4)).hasMessageContaining("CAPACITY_BELOW_RESERVED");
        assertThat(slotService.changeCapacity(ownerId, storeId, slot("19:00"), 6).remaining()).isEqualTo(1);
        assertThat(remaining()).as("19:30까지 머물러 19:00 정원에도 걸린다").containsEntry("18:00", 1);
    }

    @Test
    void vacancy_notice_waits_until_the_overlapping_guest_leaves() {
        openStore("11:00", "22:00", 60, 90, 8);
        long blocking = hold("18:00", 8);
        vacancyWatchService.watch(customer(), slot("19:00"), 2);

        vacancyWatchService.notifyVacancies();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM notices", Integer.class)).isZero();

        jdbcTemplate.update("UPDATE reservations SET status = 'CANCELED' WHERE id = ?", blocking);
        vacancyWatchService.notifyVacancies();
        assertThat(jdbcTemplate.queryForObject("SELECT time_slot_id FROM notices", Long.class)).isEqualTo(slot("19:00"));
    }

    // 시각 계산이 자정을 넘거나 0시 앞으로 가도 엉뚱한 시간대를 잡지 않는다
    @Test
    void stay_reaching_past_midnight_does_not_wrap_around() {
        openStore("00:00", "23:59", 60, 180, 8);
        hold("20:00", 8);
        assertThat(remaining()).containsEntry("00:00", 8).containsEntry("17:00", 8).containsEntry("18:00", 0);
        hold("01:00", 8);
        assertThat(remaining()).containsEntry("00:00", 0).containsEntry("03:00", 0).containsEntry("04:00", 8);
    }

    // 겹치는 시간대 5개에 동시에 예약, 결제 확정, 정원 변경이 섞여 들어온다. 초과도 데드락도 없어야 한다
    @RepeatedTest(5)
    void concurrent_bookings_across_overlapping_slots_never_exceed_seats() throws Exception {
        openStore("11:00", "22:00", 60, 150, 5);
        List<String> times = List.of("15:00", "16:00", "17:00", "18:00", "19:00");
        Payment paying = paymentRepository.save(Payment.ready(reservationRepository.findById(hold("17:00", 2)).orElseThrow(), "order", "tid"));
        jdbcTemplate.update("UPDATE payments SET status = 'APPROVING'");
        List<Long> memberIds = new ArrayList<>();
        for (int i = 0; i < 100; i++) memberIds.add(customer());
        Map<String, Long> slots = times.stream().collect(Collectors.toMap(time -> time, this::slot));

        CountDownLatch start = new CountDownLatch(1);
        int booked = 0;
        try (ExecutorService pool = Executors.newFixedThreadPool(102)) {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < 100; i++) {
                long memberId = memberIds.get(i);
                long slotId = slots.get(times.get(i % times.size()));
                futures.add(pool.submit(() -> {
                    start.await();
                    return reservationService.hold(memberId, slotId, 1);
                }));
            }
            futures.add(pool.submit(() -> {
                start.await();
                reservationService.confirmPaid(paying, BOOKED);
                return null;
            }));
            futures.add(pool.submit(() -> {
                start.await();
                return slotService.changeCapacity(ownerId, storeId, slots.get("18:00"), 4);
            }));
            start.countDown();
            for (Future<?> future : futures) {
                try {
                    if (future.get(60, TimeUnit.SECONDS) instanceof Long) booked++;
                } catch (ExecutionException e) {
                    assertThat(e.getCause()).as("마감 말고 다른 오류(데드락 등)가 없어야 함").isInstanceOf(BusinessException.class);
                }
            }
        }
        assertThat(booked).isPositive();
        ReservationInvariants.assertHold(jdbcTemplate, BOOKED);
    }

    // 확정이 커밋되기 전에 만료 시각이 되면, 옆 시간대의 새 예약이 옛 HOLD를 "만료"로 읽고 겹치는 자리를 또 가져갈 수 있다
    @Test
    void seat_being_confirmed_is_not_given_to_an_overlapping_slot() throws Exception {
        openStore("11:00", "22:00", 60, 90, 2);
        Payment paying = paymentRepository.save(Payment.ready(reservationRepository.findById(hold("18:00", 2)).orElseThrow(), "order", "tid"));
        jdbcTemplate.update("UPDATE payments SET status = 'APPROVING'");
        long rivalId = customer();
        long next = slot("19:00");
        LocalDateTime expires = BOOKED.plusMinutes(Reservation.HOLD_MINUTES);
        clock.setNow(expires.minusNanos(1_000_000));

        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<Long> rival = transaction.execute(tx -> {
                reservationService.confirmPaid(paying, BOOKED);
                clock.setNow(expires); // 아직 커밋 전
                Future<Long> booking = pool.submit(() -> reservationService.hold(rivalId, next, 2));
                assertThatThrownBy(() -> booking.get(1, TimeUnit.SECONDS)).as("확정이 끝날 때까지 기다린다").isInstanceOf(TimeoutException.class);
                return booking;
            });
            assertThatThrownBy(() -> rival.get(30, TimeUnit.SECONDS)).hasMessageContaining("SLOT_FULL");
        }
        ReservationInvariants.assertHold(jdbcTemplate, expires);
    }

    // 한 사람이 저녁 시간을 통째로 잡아 되팔 수 있었다. 다른 가게도, 이용 시간의 끝도 함께 확인한다
    @Test
    void one_person_cannot_be_in_two_places_at_once() {
        openStore("11:00", "22:00", 30, 90, 8);
        long me = customer();
        long dinner = reservationService.hold(me, slot("18:00"), 2);
        jdbcTemplate.update("UPDATE reservations SET status = 'CONFIRMED'");

        for (String time : new String[]{"17:00", "18:30", "19:00"}) {
            assertThatThrownBy(() -> reservationService.hold(me, slot(time), 2)).as(time).hasMessageContaining("OVERLAPPING_RESERVATION");
        }
        cancelAfterHold(me, "16:30"); // 18:00에 끝난다
        cancelAfterHold(me, "19:30");

        openStore("11:00", "22:00", 60, 60, 8); // 이용 시간이 60분인 다른 가게
        assertThatThrownBy(() -> reservationService.hold(me, slot("19:00"), 2)).hasMessageContaining("OVERLAPPING_RESERVATION");
        cancelAfterHold(me, "17:00");
        reservationService.changeStatus(me, dinner, ReservationStatus.CANCELED);
        cancelAfterHold(me, "19:00");
    }

    private void cancelAfterHold(long memberId, String time) {
        reservationService.changeStatus(memberId, reservationService.hold(memberId, slot(time), 2), ReservationStatus.CANCELED);
    }

    private void openStore(String open, String close, int interval, int stay, int capacity) {
        storeId = storeService.create(ownerId, new CreateStoreRequest("식당", "서울", "02-000-0000", LocalTime.parse(open),
                LocalTime.parse(close), interval, stay, capacity, 8, 5000, 14, LocalTime.of(10, 0), null)).id();
        slotService.createSlots(ownerId, storeId, new CreateSlotsRequest(DAY, DAY));
    }

    private long customer() {
        return memberRepository.save(new Member("c" + customers++ + "@test.com", "hash", "손님", "010-0000-0000", Role.CUSTOMER)).getId();
    }

    private long hold(String time, int partySize) {
        return reservationService.hold(customer(), slot(time), partySize);
    }

    private long slot(String time) {
        return slotService.listByDate(storeId, DAY).stream().filter(s -> s.startTime().toString().equals(time)).findFirst().orElseThrow().id();
    }

    private Map<String, Integer> remaining() {
        return slotService.listByDate(storeId, DAY).stream().collect(Collectors.toMap(s -> s.startTime().toString(), SlotResponse::remaining));
    }
}

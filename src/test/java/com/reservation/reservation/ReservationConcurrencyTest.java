package com.reservation.reservation;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import com.reservation.ReservationInvariants;
import com.reservation.TestcontainersConfiguration;
import com.reservation.global.error.BusinessException;
import com.reservation.global.error.ErrorCode;
import com.reservation.member.Member;
import com.reservation.member.MemberRepository;
import com.reservation.member.Role;
import com.reservation.slot.TimeSlot;
import com.reservation.slot.TimeSlotRepository;
import com.reservation.store.Store;
import com.reservation.store.StoreRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

// 정원 5명 슬롯에 100명이 동시에 1명씩 예약해도 초과 예약이 0건이어야 한다 (PLAN.md 5장).
// 클래스에 @Transactional을 붙이지 않는다: 각 스레드가 자기 트랜잭션으로 실제 DB에 커밋해야 경쟁 상황이 재현된다
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class ReservationConcurrencyTest {

    // 정원은 DB 커넥션 풀 크기(Hikari 기본 10)보다 작아야 한다. 동시에 도는 트랜잭션이 최대 10개라서
    // 정원이 10 이상이면 락이 없어도 초과 예약이 드러나지 않는다 (2주차 실험: 정원 10 → 초과 0건, 정원 5 → 10명 예약)
    private static final int CAPACITY = 5;
    private static final int REQUESTS = 100;


    @Autowired ReservationService reservationService;
    @Autowired ReservationRepository reservationRepository;
    @Autowired TimeSlotRepository timeSlotRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired MemberRepository memberRepository;
    @Autowired JdbcTemplate jdbcTemplate;

    @AfterEach
    void cleanUp() {
        // 외래키 순서대로 지운다 (자식 → 부모)
        reservationRepository.deleteAllInBatch();
        timeSlotRepository.deleteAllInBatch();
        storeRepository.deleteAllInBatch();
        memberRepository.deleteAllInBatch();
    }

    @Test
    void concurrent_holds_never_exceed_capacity() throws Exception {
        Long slotId = createSlot(CAPACITY).getId();
        // 회원을 모두 다르게: 4주차에 "같은 회원 중복 예약 금지"가 들어와도 이 테스트가 그 규칙에 걸리지 않도록
        List<Long> memberIds = createCustomers(REQUESTS);

        AtomicInteger success = new AtomicInteger();
        AtomicInteger slotFull = new AtomicInteger();
        Queue<Throwable> unexpected = new ConcurrentLinkedQueue<>();

        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(REQUESTS);
        ExecutorService pool = Executors.newFixedThreadPool(REQUESTS);

        for (Long memberId : memberIds) {
            pool.submit(() -> {
                try {
                    start.await(); // 모든 스레드가 준비된 뒤 한꺼번에 출발
                    reservationService.hold(memberId, slotId, 1);
                    success.incrementAndGet();
                } catch (BusinessException e) {
                    if (e.getErrorCode() == ErrorCode.SLOT_FULL) slotFull.incrementAndGet();
                    else unexpected.add(e);
                } catch (Throwable e) {
                    unexpected.add(e);
                } finally {
                    done.countDown();
                }
            });
        }

        start.countDown();
        assertThat(done.await(60, TimeUnit.SECONDS)).as("모든 요청이 60초 안에 끝나야 함").isTrue();
        pool.shutdown();

        List<Map<String, Object>> overbooked = ReservationInvariants.overbookedSlots(jdbcTemplate, LocalDateTime.now());
        System.out.printf("[동시성] 성공=%d, 마감 거절=%d, 예상 못 한 예외=%d, 초과 예약 슬롯=%s%n",
                success.get(), slotFull.get(), unexpected.size(), overbooked);

        assertThat(unexpected).as("예상 못 한 예외").isEmpty();
        assertThat(overbooked).as("초과 예약된 슬롯 (불변식 위반)").isEmpty();
        assertThat(success.get()).as("정원만큼만 성공").isEqualTo(CAPACITY);
        assertThat(slotFull.get()).as("나머지는 마감으로 거절").isEqualTo(REQUESTS - CAPACITY);
    }

    // 같은 회원이 같은 슬롯을 동시에 10번 눌러도 유효 예약은 1건이어야 한다 (불변식 2).
    // 위 테스트는 회원이 모두 달라서 이 경우를 잡지 못한다 (4주차 중간점검 QA 지적)
    @Test
    void same_member_concurrent_holds_create_only_one() throws Exception {
        Long slotId = createSlot(CAPACITY).getId();
        Long memberId = createCustomers(1).get(0);
        int threads = 10;

        AtomicInteger success = new AtomicInteger();
        AtomicInteger duplicate = new AtomicInteger();
        Queue<Throwable> unexpected = new ConcurrentLinkedQueue<>();
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        for (int i = 0; i < threads; i++) {
            pool.submit(() -> {
                try {
                    start.await();
                    reservationService.hold(memberId, slotId, 1);
                    success.incrementAndGet();
                } catch (BusinessException e) {
                    if (e.getErrorCode() == ErrorCode.DUPLICATE_RESERVATION) duplicate.incrementAndGet();
                    else unexpected.add(e);
                } catch (Throwable e) {
                    unexpected.add(e);
                } finally {
                    done.countDown();
                }
            });
        }
        start.countDown();
        assertThat(done.await(60, TimeUnit.SECONDS)).isTrue();
        pool.shutdown();

        assertThat(unexpected).as("예상 못 한 예외").isEmpty();
        assertThat(success.get()).as("한 건만 성공").isEqualTo(1);
        assertThat(duplicate.get()).isEqualTo(threads - 1);
        ReservationInvariants.assertHold(jdbcTemplate, LocalDateTime.now());
    }

    private TimeSlot createSlot(int capacity) {
        Member owner = memberRepository.save(new Member("owner@test.com", "hash", "사장님", "010-0000-0000", Role.OWNER));
        Store store = storeRepository.save(Store.builder()
                .owner(owner)
                .name("테스트 식당")
                .address("서울")
                .phone("02-000-0000")
                .openTime(LocalTime.of(11, 0))
                .closeTime(LocalTime.of(22, 0))
                .slotIntervalMinutes(60)
                .defaultCapacity(capacity)
                .maxPartySize(6)
                .depositPerPerson(5000)
                .bookingOpenDaysBefore(14)
                .bookingOpenTime(LocalTime.of(10, 0))
                .build());
        return timeSlotRepository.save(new TimeSlot(store, LocalDate.now().plusDays(7), LocalTime.of(18, 0), capacity));
    }

    private List<Long> createCustomers(int count) {
        List<Member> customers = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            customers.add(new Member("customer" + i + "@test.com", "hash", "손님" + i,
                    "010-1111-" + String.format("%04d", i), Role.CUSTOMER));
        }
        return memberRepository.saveAll(customers).stream().map(Member::getId).toList();
    }
}

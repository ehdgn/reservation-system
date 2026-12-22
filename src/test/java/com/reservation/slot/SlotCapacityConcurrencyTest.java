package com.reservation.slot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import com.reservation.ApiTestSupport;
import com.reservation.ReservationInvariants;
import com.reservation.global.error.BusinessException;
import com.reservation.global.error.ErrorCode;
import com.reservation.member.Member;
import com.reservation.member.MemberRepository;
import com.reservation.member.Role;
import com.reservation.reservation.ReservationService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

// 정원 줄이기와 예약이 동시에 들어와도 초과 예약이 생기면 안 된다 (4주차 중간점검 막힘 이슈 1).
// 정원 변경이 슬롯 락을 잡지 않으면 "유효 인원 확인 → 정원 변경" 사이에 예약이 끼어들 수 있다
class SlotCapacityConcurrencyTest extends ApiTestSupport {

    static final LocalDate DAY = LocalDate.of(2027, 3, 8);
    static final int ROUNDS = 5;      // 타이밍에 따라 드러나는 문제라 여러 슬롯에서 반복한다
    static final int CUSTOMERS = 20;

    @Autowired SlotService slotService;
    @Autowired ReservationService reservationService;
    @Autowired MemberRepository memberRepository;

    @Test
    void reducing_capacity_during_reservations_never_overbooks() throws Exception {
        clock.setNow(LocalDateTime.of(2027, 2, 20, 12, 0));
        Cookie owner = signUpAndLogin("owner@test.com", Role.OWNER);
        long storeId = createStore(owner);
        createSlots(owner, storeId, DAY, DAY).andExpect(status().isCreated());
        long ownerId = jdbcTemplate.queryForObject("SELECT id FROM members WHERE email = 'owner@test.com'", Long.class);

        // 회원가입 API는 비밀번호 해시 때문에 느려서 회원을 직접 저장한다 (이 테스트는 로그인이 필요 없음)
        List<Long> customerIds = new ArrayList<>();
        for (int i = 0; i < CUSTOMERS * ROUNDS; i++) { // 결제 전 예약은 한 사람당 1개라 회차마다 다른 손님을 쓴다
            customerIds.add(memberRepository.save(new Member("c" + i + "@test.com", "hash", "손님" + i, "010-0000-0000", Role.CUSTOMER)).getId());
        }
        clock.setNow(LocalDateTime.of(2027, 3, 1, 12, 0));

        Queue<Throwable> unexpected = new ConcurrentLinkedQueue<>();
        for (int round = 0; round < ROUNDS; round++) {
            long slotId = slotId(storeId, DAY, round);
            slotService.changeCapacity(ownerId, storeId, slotId, 10);

            // 손님 20명이 1명씩 예약하는 동안 사장님이 정원을 10 → 5로 줄인다
            CountDownLatch start = new CountDownLatch(1);
            CountDownLatch done = new CountDownLatch(CUSTOMERS + 1);
            ExecutorService pool = Executors.newFixedThreadPool(CUSTOMERS + 1);
            pool.submit(() -> run(start, done, unexpected, () -> slotService.changeCapacity(ownerId, storeId, slotId, 5),
                    ErrorCode.CAPACITY_BELOW_RESERVED));
            for (Long customerId : customerIds.subList(round * CUSTOMERS, (round + 1) * CUSTOMERS)) {
                pool.submit(() -> run(start, done, unexpected, () -> reservationService.hold(customerId, slotId, 1),
                        ErrorCode.SLOT_FULL));
            }
            start.countDown();
            assertThat(done.await(60, TimeUnit.SECONDS)).isTrue();
            pool.shutdown();
        }

        assertThat(unexpected).as("예상 못 한 예외").isEmpty();
        ReservationInvariants.assertHold(jdbcTemplate, LocalDateTime.of(2027, 3, 1, 12, 0));
    }

    private void run(CountDownLatch start, CountDownLatch done, Queue<Throwable> unexpected, Runnable action, ErrorCode expectedRejection) {
        try {
            start.await();
            action.run();
        } catch (BusinessException e) {
            if (e.getErrorCode() != expectedRejection) unexpected.add(e);
        } catch (Throwable e) {
            unexpected.add(e);
        } finally {
            done.countDown();
        }
    }
}

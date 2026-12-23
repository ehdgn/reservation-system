package com.reservation.demo;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.LocalDateTime;

import com.reservation.ApiTestSupport;
import com.reservation.member.MemberRepository;
import com.reservation.member.MemberService;
import com.reservation.slot.SlotService;
import com.reservation.store.StoreService;
import jakarta.validation.Validator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

class DemoDataTest extends ApiTestSupport {

    @Autowired MemberRepository memberRepository;
    @Autowired MemberService memberService;
    @Autowired StoreService storeService;
    @Autowired SlotService slotService;
    @Autowired Validator validator;
    @Autowired ApplicationContext context;

    DemoData demoData;

    // 다른 테스트에 예시 식당이 섞이지 않도록 설정은 끈 채로 직접 만든다
    @BeforeEach
    void setUp() {
        demoData = new DemoData(memberRepository, memberService, storeService, slotService, clock);
    }

    @Test
    void running_again_adds_nothing() {
        demoData.fill();
        int slots = count("time_slots");
        demoData.fill();

        assertThat(count("stores")).isEqualTo(DemoData.STORES.size());
        assertThat(count("time_slots")).isEqualTo(slots).isPositive();
        assertThat(count("members")).isEqualTo(1);
    }

    @Test
    void days_that_passed_are_replaced_with_new_ones() {
        demoData.fill();
        clock.setNow(LocalDateTime.now(clock).plusDays(40)); // 처음 만든 시간대가 모두 지난 뒤

        demoData.fill();

        LocalDate today = LocalDate.now(clock);
        Integer storesWithSlots = jdbcTemplate.queryForObject(
                "SELECT COUNT(DISTINCT store_id) FROM time_slots WHERE slot_date > ?", Integer.class, today);
        assertThat(storesWithSlots).isEqualTo(DemoData.STORES.size());
        assertThat(count("stores")).isEqualTo(DemoData.STORES.size());
    }

    // 서비스를 직접 부르면 컨트롤러의 @Valid를 지나지 않으므로 여기서 확인한다
    @Test
    void sample_stores_pass_the_same_validation_as_real_ones() {
        assertThat(DemoData.STORES).allSatisfy(store -> {
            assertThat(validator.validate(store)).isEmpty();
            assertThat(store.bookingOpenDaysBefore()).isLessThanOrEqualTo(DemoData.DAYS_AHEAD);
        });
    }

    @Test
    void it_is_off_unless_turned_on() {
        assertThat(context.getBeanProvider(DemoData.class).getIfAvailable()).isNull();
    }

    private int count(String table) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }
}

package com.reservation.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import com.reservation.ApiTestSupport;
import com.reservation.ReservationInvariants;
import com.reservation.member.MemberRepository;
import com.reservation.member.MemberService;
import com.reservation.member.Role;
import com.reservation.member.SignUpRequest;
import com.reservation.reservation.ReservationRepository;
import com.reservation.slot.SlotService;
import com.reservation.slot.TimeSlotRepository;
import com.reservation.store.StoreRepository;
import com.reservation.store.StoreService;
import jakarta.servlet.http.Cookie;
import jakarta.validation.Validator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.MediaType;
import org.springframework.transaction.support.TransactionTemplate;

class DemoDataTest extends ApiTestSupport {

    @Autowired MemberRepository memberRepository;
    @Autowired MemberService memberService;
    @Autowired StoreService storeService;
    @Autowired StoreRepository storeRepository;
    @Autowired SlotService slotService;
    @Autowired TimeSlotRepository timeSlotRepository;
    @Autowired ReservationRepository reservationRepository;
    @Autowired TransactionTemplate transaction;
    @Autowired Validator validator;
    @Autowired ApplicationContext context;

    DemoData demoData;

    // 다른 테스트에 예시 식당이 섞이지 않도록 설정은 끈 채로 직접 만든다
    @BeforeEach
    void setUp() {
        demoData = new DemoData(memberRepository, memberService, storeService, storeRepository, slotService, timeSlotRepository, reservationRepository, transaction, clock);
    }

    @Test
    void running_again_adds_nothing() {
        clock.setNow(LocalDateTime.of(2027, 7, 1, 12, 0)); // 이번 달과 다음 달이 모두 31일이라 가장 많이 만드는 날
        demoData.fill();
        assertThat(jdbcTemplate.queryForObject("SELECT MAX(slot_date) FROM time_slots", LocalDate.class)).isEqualTo("2027-08-31");
        int slots = count("time_slots");
        demoData.fill();

        assertThat(count("stores")).isEqualTo(DemoData.STORES.size());
        assertThat(count("time_slots")).isEqualTo(slots).isPositive();
        assertThat(count("members")).isEqualTo(6); // 예시 사장님과 손님 5명
        assertThat(count("store_logos")).isEqualTo(DemoData.STORES.size());
        assertThat(jdbcTemplate.queryForObject("SELECT MAX(id) - MIN(id) + 1 FROM store_logos", Integer.class)).as("매시간 다시 올리지 않는다").isEqualTo(DemoData.STORES.size());
    }

    // 서버 두 대가 동시에 켜진 상황. 처음이라 사장님도 없을 때와, 사장님만 만들어진 순간에 겹쳤을 때
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void two_servers_starting_together_fill_once(boolean ownerExists) throws Exception {
        if (ownerExists) memberService.signUp(new SignUpRequest(DemoData.OWNER_EMAIL, "password1234", "예시 사장님", "010-0000-0000", Role.OWNER));
        CyclicBarrier start = new CyclicBarrier(2);
        Callable<Void> server = () -> {
            start.await();
            demoData.fill();
            return null;
        };
        try (ExecutorService servers = Executors.newFixedThreadPool(2)) {
            for (Future<Void> result : servers.invokeAll(List.of(server, server))) result.get(); // 어느 쪽도 실패하지 않는다
        }

        assertThat(count("stores")).isEqualTo(DemoData.STORES.size());
        assertThat(count("members")).isEqualTo(6);
    }

    // 로고 기능이 생기기 전에 만들어진 예시 식당
    @Test
    void sample_stores_without_a_logo_get_one() {
        demoData.fill();
        jdbcTemplate.execute("DELETE FROM store_logos");

        demoData.fill();

        assertThat(count("store_logos")).isEqualTo(DemoData.STORES.size());
        assertThat(DemoData.LOGOS).hasSize(DemoData.STORES.size() + 1);
    }

    // 자정 직후, 영업 중, 자정 직전. 어느 시각에 체험해도 같은 예약이 있고, 노쇼 처리와 빈자리 알림을 해 볼 수 있다
    @ParameterizedTest
    @ValueSource(strings = {"00:00", "12:30", "18:00", "23:59"})
    void trial_owner_gets_one_hidden_store_with_visits(LocalTime time) throws Exception {
        clock.setNow(LocalDate.of(2027, 3, 8).atTime(time));
        Cookie owner = signUpAndLogin("trial@test.com", Role.OWNER);
        long ownerId = memberRepository.findByEmail("trial@test.com").orElseThrow().getId();
        giveStore(ownerId);
        giveStore(ownerId);

        long storeId = storeService.listByOwner(ownerId).getFirst().id();
        assertThat(count("stores")).isEqualTo(1);
        assertThat(count("store_logos")).isEqualTo(1);
        ReservationInvariants.assertHold(jdbcTemplate, LocalDateTime.now(clock));
        assertThat(jdbcTemplate.queryForList("SELECT DISTINCT status FROM reservations", String.class)).containsExactly("CONFIRMED");
        assertThat(slotService.listByDate(storeId, LocalDate.of(2027, 3, 9))).filteredOn(slot -> slot.remaining() == 0)
                .extracting(slot -> slot.startTime().toString()).containsExactly("17:00", "17:30", "18:00", "18:30", "19:00"); // 90분 이용이라 앞뒤도 마감. 19:30부터 다시 받는다
        assertThat(storeService.list("", PageRequest.of(0, 20))).isEmpty();
        assertThat(storeService.popular(4)).isEmpty();
        mockMvc.perform(get("/owner/stores/" + storeId).cookie(owner)).andExpect(status().isOk())
                .andExpect(content().string(containsString("체험용 예시 가게")));
        mockMvc.perform(get("/stores/" + storeId)).andExpect(status().isOk());

        Long yesterday = jdbcTemplate.queryForObject("SELECT MIN(r.id) FROM reservations r JOIN time_slots s ON s.id = r.time_slot_id WHERE s.slot_date = '2027-03-07'", Long.class);
        mockMvc.perform(patch("/api/v1/reservations/" + yesterday).cookie(owner).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"NO_SHOW\"}")).andExpect(status().isOk());
    }

    @Test
    void trial_store_address_is_for_owners_and_absent_when_demo_is_off() throws Exception {
        mockMvc.perform(post("/api/v1/demo/store").with(csrf())).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/demo/store").cookie(signUpAndLogin("c@test.com", Role.CUSTOMER)).with(csrf())).andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/demo/store").cookie(signUpAndLogin("o@test.com", Role.OWNER)).with(csrf())).andExpect(status().isNotFound());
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
        assertThat(validator.validate(DemoData.TRIAL_STORE)).isEmpty();
        assertThat(DemoData.STORES).allSatisfy(store -> assertThat(validator.validate(store)).isEmpty());
    }

    @Test
    void it_is_off_unless_turned_on() {
        assertThat(context.getBeanProvider(DemoData.class).getIfAvailable()).isNull();
    }

    // 직접 만든 객체라 @Transactional이 동작하지 않아 트랜잭션을 대신 연다
    private void giveStore(long ownerId) {
        transaction.executeWithoutResult(tx -> demoData.giveStore(ownerId));
    }

    private int count(String table) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }
}

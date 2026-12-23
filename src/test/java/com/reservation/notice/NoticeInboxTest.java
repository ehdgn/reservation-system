package com.reservation.notice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;

import com.reservation.ApiTestSupport;
import com.reservation.member.Role;
import com.reservation.reservation.ReservationService;
import jakarta.persistence.EntityManagerFactory;
import jakarta.servlet.http.Cookie;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;

// 알림함과 SSE: 내 것만 보이고, 커밋된 것만, 어느 서버에서 생겨도 바로 온다
class NoticeInboxTest extends ApiTestSupport {

    static final LocalDate DAY = LocalDate.of(2027, 3, 8);
    static final LocalDateTime NOW = LocalDateTime.of(2027, 3, 1, 12, 0);

    @Autowired NoticeService noticeService;
    @Autowired NoticeStream noticeStream;
    @Autowired ReservationService reservationService;
    @Autowired TransactionTemplate transaction;
    @Autowired EntityManagerFactory entityManagerFactory;

    Cookie owner;
    Cookie customer;
    long customerId;
    long storeId;

    @BeforeEach
    void setUp() throws Exception {
        clock.setNow(NOW);
        owner = signUpAndLogin("owner@test.com", Role.OWNER);
        customer = signUpAndLogin("customer@test.com", Role.CUSTOMER);
        customerId = memberId("customer@test.com");
        storeId = createStore(owner);
        createSlots(owner, storeId, DAY, DAY).andExpect(status().isCreated());
    }

    @AfterEach
    void closeStreams() {
        noticeStream.closeAll();
    }

    @Test
    void newest_notice_comes_first_and_only_mine_are_shown() throws Exception {
        noticeService.add(booking(customerId, 0), NoticeType.CONFIRMED);
        noticeService.add(booking(customerId, 1), NoticeType.STORE_CANCELED);
        Cookie other = signUpAndLogin("other@test.com", Role.CUSTOMER);

        mockMvc.perform(get("/api/v1/notices").cookie(customer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.content[0].title").value("테스트 식당 3월 8일 (월) 12:00 예약이 가게 사정으로 취소됐어요"))
                .andExpect(jsonPath("$.content[0].read").value(false))
                .andExpect(jsonPath("$.content[1].type").value("CONFIRMED"));
        mockMvc.perform(get("/api/v1/notices").cookie(other)).andExpect(jsonPath("$.totalElements").value(0));
    }

    // 화면을 보는 사이에 온 알림은 읽지 않은 것으로 남고, 남의 알림은 번호를 알아도 바꿀 수 없다
    @Test
    void reading_marks_only_mine_up_to_what_was_shown() throws Exception {
        noticeService.add(booking(customerId, 0), NoticeType.CONFIRMED);
        long shown = lastNoticeId();
        noticeService.add(booking(customerId, 1), NoticeType.CONFIRMED);
        Cookie other = signUpAndLogin("other@test.com", Role.CUSTOMER);

        read(other, lastNoticeId()).andExpect(status().isNoContent());
        assertThat(noticeService.unread(customerId).count()).isEqualTo(2);
        read(customer, shown).andExpect(status().isNoContent());
        assertThat(noticeService.unread(customerId).count()).isEqualTo(1);
        mockMvc.perform(patch("/api/v1/notices").cookie(customer).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isBadRequest());
    }

    @Test
    void only_customers_have_an_inbox() throws Exception {
        mockMvc.perform(get("/notices")).andExpect(redirectedUrl("/login?next=%2Fnotices"));
        for (String path : new String[]{"/api/v1/notices", "/api/v1/notices/stream"}) {
            mockMvc.perform(get(path)).andExpect(status().isUnauthorized());
            mockMvc.perform(get(path).cookie(owner)).andExpect(status().isForbidden());
        }
        mockMvc.perform(get("/").cookie(owner)).andExpect(content().string(not(containsString("id=\"bell\""))));
        mockMvc.perform(get("/").cookie(customer)).andExpect(content().string(containsString("id=\"bell\"")));
    }

    @Test
    void page_shows_which_are_new() throws Exception {
        mockMvc.perform(get("/notices").cookie(customer)).andExpect(content().string(containsString("아직 받은 알림이 없습니다")));
        noticeService.add(booking(customerId, 0), NoticeType.CONFIRMED);
        mockMvc.perform(get("/notices").cookie(customer)).andExpect(status().isOk())
                .andExpect(content().string(allOf(containsString("새 알림"), containsString("예약이 확정됐어요"), containsString("예약금 10,000원을"))));
        read(customer, lastNoticeId());
        mockMvc.perform(get("/notices").cookie(customer)).andExpect(content().string(not(containsString("새 알림</span>"))));
    }

    @Test
    void list_does_not_query_per_notice() throws Exception {
        noticeService.add(booking(customerId, 0), NoticeType.CONFIRMED);
        long one = queries();
        for (int i = 1; i < 6; i++) noticeService.add(booking(customerId, i), NoticeType.CONFIRMED);
        assertThat(queries()).isEqualTo(one);
    }

    @Test
    void open_page_gets_the_current_state_then_each_change() throws Exception {
        noticeService.add(booking(customerId, 0), NoticeType.CONFIRMED);
        MvcResult stream = connect(customer);
        assertThat(received(stream)).contains("event:unread", "\"count\":1");

        noticeService.add(booking(customerId, 1), NoticeType.STORE_CANCELED);
        waitFor(stream, "\"count\":2");
        assertThat(received(stream)).contains("가게 사정으로 취소됐어요");

        read(customer, lastNoticeId());
        waitFor(stream, "\"count\":0");
    }

    @Test
    void others_do_not_receive_my_notice() throws Exception {
        MvcResult mine = connect(customer);
        MvcResult others = connect(signUpAndLogin("other@test.com", Role.CUSTOMER));
        noticeService.add(booking(customerId, 0), NoticeType.CONFIRMED);
        waitFor(mine, "\"count\":1");
        assertThat(received(others)).doesNotContain("\"count\":1");
    }

    // 다른 서버가 DB에 쓰고 Redis로 알린 상황. 이 서버의 서비스를 거치지 않는다
    @Test
    void notice_made_by_another_server_arrives_through_redis() throws Exception {
        MvcResult stream = connect(customer);
        jdbcTemplate.update("""
                INSERT INTO notices (reservation_id, member_id, type, status, attempts, next_attempt_at, created_at, updated_at)
                VALUES (?, ?, 'CONFIRMED', 'NO_MAIL', 0, ?, ?, ?)""", booking(customerId, 0), customerId, NOW, NOW, NOW);
        redisTemplate.convertAndSend(NoticeStream.CHANNEL, String.valueOf(customerId));
        waitFor(stream, "\"count\":1");
    }

    // 취소가 되돌려지면 알림도 신호도 없어야 한다. 커밋 전에 알리면 여기서 "count":0이 한 번 더 온다
    @Test
    void rolled_back_work_leaves_no_notice_and_no_signal() throws Exception {
        long id = booking(customerId, 0);
        MvcResult stream = connect(customer);
        String before = received(stream);
        transaction.executeWithoutResult(tx -> {
            noticeService.add(id, NoticeType.STORE_CANCELED);
            tx.setRollbackOnly();
        });
        // 뒤에 보낸 다른 신호가 도착했으면 앞의 신호도 이미 도착했어야 한다
        noticeService.add(booking(customerId, 1), NoticeType.CONFIRMED);
        waitFor(stream, "\"count\":1");
        assertThat(received(stream).substring(before.length())).containsOnlyOnce("event:unread");
    }

    // 메일 없이 알림함에만 남는 알림은 메일 보내기 작업이 건드리지 않는다
    @Test
    void inbox_only_notice_is_not_mailed() throws Exception {
        noticeService.add(booking(customerId, 0), NoticeType.CONFIRMED);
        noticeService.sendPending();
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM notices", String.class)).isEqualTo("NO_MAIL");
    }

    @Test
    void closed_connections_are_forgotten() throws Exception {
        MvcResult stream = connect(customer);
        assertThat(noticeStream.connectionCount()).isEqualTo(1);
        noticeStream.closeAll();
        mockMvc.perform(asyncDispatch(stream)).andExpect(status().isOk());
        noticeStream.heartbeat(); // 끝난 연결에 보내도 오류가 나지 않고 치워진다
        assertThat(noticeStream.connectionCount()).isZero();
    }

    private MvcResult connect(Cookie who) throws Exception {
        return mockMvc.perform(get("/api/v1/notices/stream").cookie(who))
                .andExpect(request().asyncStarted()).andExpect(status().isOk()).andReturn();
    }

    private String received(MvcResult stream) throws Exception {
        return stream.getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private void waitFor(MvcResult stream, String text) throws Exception {
        Instant until = Instant.now().plus(Duration.ofSeconds(5));
        while (!received(stream).contains(text) && Instant.now().isBefore(until)) Thread.sleep(20);
        assertThat(received(stream)).contains(text);
    }

    private long queries() throws Exception {
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        statistics.clear();
        try {
            mockMvc.perform(get("/api/v1/notices").cookie(customer)).andExpect(status().isOk());
            return statistics.getPrepareStatementCount();
        } finally {
            statistics.setStatisticsEnabled(false); // 켜 두면 쿼리 수를 세는 다른 테스트에 섞인다
        }
    }

    private ResultActions read(Cookie who, long upTo) throws Exception {
        return mockMvc.perform(patch("/api/v1/notices").cookie(who).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"readUpTo\":" + upTo + "}"));
    }

    // 결제까지 끝난 2명 예약 (0 = 11:00)
    private long booking(long memberId, int slotIndex) throws Exception {
        long id = reservationService.hold(memberId, slotId(storeId, DAY, slotIndex), 2);
        jdbcTemplate.update("UPDATE reservations SET status = 'CONFIRMED' WHERE id = ?", id);
        return id;
    }

    private long lastNoticeId() {
        return jdbcTemplate.queryForObject("SELECT MAX(id) FROM notices", Long.class);
    }

    private long memberId(String email) {
        return jdbcTemplate.queryForObject("SELECT id FROM members WHERE email = ?", Long.class, email);
    }
}

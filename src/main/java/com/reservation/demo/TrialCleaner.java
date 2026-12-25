package com.reservation.demo;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

// 오래된 체험 계정과 그 계정의 가게, 예약을 지운다. 체험 버튼을 누를 때마다 계정이 새로 생겨 쌓이기 때문이다. DEMO_DATA=true일 때만 동작한다.
// 진짜 서비스의 기록은 지우지 않으므로 지우는 코드는 다른 서비스에 두지 않고 여기에만 둔다.
// 여러 표를 한꺼번에 비우는 일이라 엔티티를 하나씩 읽지 않고 SQL로 지운다
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "demo.data", havingValue = "true")
public class TrialCleaner {

    // app.js가 만드는 이메일: demo-(16진수 32자)@example.com. LIKE에서 _는 아무 글자 하나라, 길이가 다른 예시 사장님과 예시 손님은 걸리지 않는다
    static final String TRIAL_EMAIL = "demo-" + "_".repeat(32) + "@example.com";
    // 로그아웃하거나 30분을 쉬면 다시 들어올 수 없는 계정이라 하루면 충분하다
    static final Duration KEEP = Duration.ofDays(1);

    private static final String STORE_SLOTS = "(SELECT t.id FROM time_slots t JOIN stores s ON s.id = t.store_id WHERE s.owner_id = :id)";
    // 체험 손님이 한 예약과, 체험 가게에 넣어 둔 예시 손님의 예약
    private static final String RESERVATIONS = "(SELECT id FROM (SELECT r.id FROM reservations r WHERE r.member_id = :id"
            + " UNION SELECT r.id FROM reservations r JOIN members m ON m.id = r.member_id"
            + " WHERE r.time_slot_id IN " + STORE_SLOTS + " AND m.email LIKE 'demo-guest-%@example.com') mine)";
    private static final String UNFINISHED_PAYMENT = "('APPROVING', 'REFUND_PENDING', 'REFUNDING', 'REFUND_FAILED')";

    // 자식 표부터 지운다. 고른 뒤에 진짜 손님이 예약하거나 환불이 시작되면 그 행은 남고, 외래키가 부모를 지우지 못하게 막아 전부 되돌려진다
    private static final List<String> DELETES = List.of(
            "DELETE FROM payments WHERE reservation_id IN " + RESERVATIONS + " AND status NOT IN " + UNFINISHED_PAYMENT,
            "DELETE FROM notices WHERE member_id = :id OR reservation_id IN " + RESERVATIONS + " OR time_slot_id IN " + STORE_SLOTS,
            "DELETE FROM vacancy_watches WHERE member_id = :id OR time_slot_id IN " + STORE_SLOTS,
            "DELETE FROM reservations WHERE id IN " + RESERVATIONS,
            "DELETE FROM time_slots WHERE store_id IN (SELECT id FROM stores WHERE owner_id = :id)",
            "DELETE FROM stores WHERE owner_id = :id", // 휴무일과 로고는 함께 지워진다 (ON DELETE CASCADE)
            "DELETE FROM members WHERE id = :id");

    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;
    private final Clock clock;

    @Scheduled(cron = "${schedule.clean-trials}")
    public void clean() {
        // 끝나지 않은 결제가 있거나, 다른 손님이 이 계정의 가게에 예약했으면 남겨 두고 다음에 다시 본다
        List<Long> trials = jdbc.sql("""
                SELECT m.id FROM members m WHERE m.email LIKE :email AND m.created_at < :before
                AND NOT EXISTS (SELECT 1 FROM reservations r JOIN payments p ON p.reservation_id = r.id
                    WHERE r.member_id = m.id AND p.status IN %s)
                AND NOT EXISTS (SELECT 1 FROM stores s JOIN time_slots t ON t.store_id = s.id JOIN reservations r ON r.time_slot_id = t.id
                    JOIN members guest ON guest.id = r.member_id
                    WHERE s.owner_id = m.id AND guest.id <> m.id AND guest.email NOT LIKE 'demo-guest-%%@example.com')
                """.formatted(UNFINISHED_PAYMENT))
                .param("email", TRIAL_EMAIL).param("before", LocalDateTime.now(clock).minus(KEEP))
                .query(Long.class).list();
        int deleted = 0;
        for (Long id : trials) {
            try {
                if (Boolean.TRUE.equals(transaction.execute(tx -> delete(id)))) deleted++;
            } catch (RuntimeException e) {
                // 하나가 실패해도 나머지는 계속한다. 실패한 계정은 그대로 남아 다음에 다시 시도한다
                log.error("체험 계정 정리 실패: 회원 {}", id, e);
            }
        }
        if (deleted > 0) log.info("오래된 체험 계정 {}개를 지웠습니다", deleted);
    }

    private boolean delete(Long id) {
        // 다른 서버가 지우는 중이거나 이미 지웠으면 건너뛴다
        if (jdbc.sql("SELECT id FROM members WHERE id = :id FOR UPDATE SKIP LOCKED").param("id", id).query(Long.class).optional().isEmpty()) return false;
        DELETES.forEach(sql -> jdbc.sql(sql).param("id", id).update());
        return true;
    }
}

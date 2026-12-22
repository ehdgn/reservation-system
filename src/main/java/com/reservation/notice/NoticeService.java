package com.reservation.notice;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

import com.reservation.reservation.Reservation;
import com.reservation.reservation.ReservationStatus;
import com.reservation.store.Store;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Limit;
import org.springframework.mail.MailSender;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

// 할 일은 DB(notices)에 있어서 서버가 꺼졌다 켜져도 이어진다.
// 메일 서버를 기다리는 동안 DB 커넥션을 붙잡지 않도록 이 클래스에는 @Transactional을 붙이지 않는다 (PaymentService와 같은 이유)
@Slf4j
@Service
@RequiredArgsConstructor
public class NoticeService {

    static final int MAX_ATTEMPTS = 6;
    static final int FIRST_RETRY_MINUTES = 5; // 실패할 때마다 두 배. 5, 10, 20, 40, 80분이라 메일 서버가 2시간쯤 멈춰도 보낸다
    private static final Limit BATCH = Limit.of(20);
    private static final DateTimeFormatter VISIT_TIME = DateTimeFormatter.ofPattern("M월 d일 (E) HH:mm", Locale.KOREAN);

    private final NoticeRepository noticeRepository;
    private final MailSender mailSender;
    private final Clock clock;
    @Value("${app.base-url}") private String baseUrl;
    @Value("${notice.from}") private String from;

    // 방문 전날 10시부터. 저녁에 보내면 24시간이 남지 않아 전액 환불로 취소할 기회가 없는 손님이 많다.
    // 한 번만 돌면 그때 서버가 꺼져 있던 날은 통째로 빠지므로 20시까지 매시간 빠진 예약을 찾는다
    @Scheduled(cron = "${schedule.visit-reminders}")
    public void createVisitReminders() {
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDate today = now.toLocalDate();
        for (Long reservationId : noticeRepository.findReservationsToRemind(today.plusDays(1), today.atStartOfDay())) {
            noticeRepository.add(reservationId, NoticeType.VISIT_REMINDER.name(), now);
        }
    }

    // 메일을 보낸 직후 SENT로 바꾸기 전에 서버가 꺼지면 같은 메일이 한 번 더 갈 수 있다. 못 받는 것보다 낫다고 보았다
    @Scheduled(cron = "${schedule.send-notices}")
    public void sendPending() {
        for (Notice notice : noticeRepository.findSendable(LocalDateTime.now(clock), BATCH)) {
            LocalDateTime now = LocalDateTime.now(clock);
            LocalDateTime retryAt = now.plusMinutes((long) FIRST_RETRY_MINUTES << notice.getAttempts());
            if (noticeRepository.claim(notice.getId(), retryAt, now) == 0) continue;

            noticeRepository.finish(notice.getId(), send(notice, now), now);
        }
    }

    private NoticeStatus send(Notice notice, LocalDateTime now) {
        Reservation reservation = notice.getReservation();
        if (notice.getType() == NoticeType.VISIT_REMINDER && (reservation.getStatus() != ReservationStatus.CONFIRMED
                || !now.isBefore(reservation.getTimeSlot().startsAt()))) {
            return NoticeStatus.SKIPPED;
        }
        try {
            mailSender.send(message(notice.getType(), reservation));
            return NoticeStatus.SENT;
        } catch (RuntimeException e) {
            // 하나가 실패해도 나머지는 계속 보낸다
            int attempts = notice.getAttempts() + 1;
            log.error("메일 보내기 실패: 알림 {}, {}/{}번째", notice.getId(), attempts, MAX_ATTEMPTS, e);
            return attempts < MAX_ATTEMPTS ? NoticeStatus.PENDING : NoticeStatus.FAILED;
        }
    }

    private SimpleMailMessage message(NoticeType type, Reservation reservation) {
        Store store = reservation.getTimeSlot().getStore();
        String visitTime = reservation.getTimeSlot().startsAt().format(VISIT_TIME);
        String title = switch (type) {
            case VISIT_REMINDER -> "예약을 알려드려요";
            case STORE_CANCELED -> "예약이 가게 사정으로 취소됐어요";
        };
        String guide = switch (type) {
            case VISIT_REMINDER -> """
                    못 오시게 되면 미리 취소해 주세요. 방문 24시간 전까지는 예약금을 모두, 그 뒤에는 절반을 돌려드려요.
                    취소하지 않고 오지 않으시면 예약금을 돌려드릴 수 없어요.""";
            case STORE_CANCELED -> "결제하신 예약금 %,d원은 모두 돌려드려요.".formatted(reservation.getDepositAmount());
        };
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(reservation.getMember().getEmail());
        message.setSubject("%s %s %s".formatted(store.getName(), visitTime, title));
        message.setText("""
                %s님, %s.

                식당: %s
                주소: %s
                전화: %s
                시간: %s
                인원: %d명

                %s

                내 예약 보기: %s/reservations
                """.formatted(reservation.getMember().getName(), title, store.getName(), store.getAddress(), store.getPhone(),
                visitTime, reservation.getPartySize(), guide, baseUrl));
        return message;
    }
}

package com.reservation.notice;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

import com.reservation.payment.PaymentRepository;
import com.reservation.reservation.Reservation;
import com.reservation.reservation.ReservationStatus;
import com.reservation.slot.TimeSlot;
import com.reservation.store.Store;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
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
    static final int VACANCY_MAIL_MINUTES = 10; // 이보다 늦은 빈자리 메일은 보내지 않는다. 자리가 이미 나갔을 때가 많다
    private static final Limit BATCH = Limit.of(20);
    private static final DateTimeFormatter VISIT_TIME = DateTimeFormatter.ofPattern("M월 d일 (E) HH:mm", Locale.KOREAN);

    private final NoticeRepository noticeRepository;
    private final PaymentRepository paymentRepository;
    private final MailSender mailSender;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    @Value("${app.base-url}") private String baseUrl;
    @Value("${notice.from}") private String from;

    // 부르는 쪽의 트랜잭션에 참여한다. 예약 취소가 되돌려지면 알림도 남지 않는다. 같은 알림을 다시 넣으면 그대로 둔다
    public void add(Long reservationId, NoticeType type) {
        add(reservationId, null, noticeRepository.findMemberId(reservationId), type);
    }

    // 예약이 없는 알림이라 DB가 중복을 막아 주지 않는다. 신청을 지운 쪽만 부른다 (VacancyWatchService)
    public void addVacancy(Long memberId, Long slotId) {
        add(null, slotId, memberId, NoticeType.VACANCY);
    }

    private void add(Long reservationId, Long slotId, Long memberId, NoticeType type) {
        NoticeStatus status = type.isMailed() ? NoticeStatus.PENDING : NoticeStatus.NO_MAIL;
        noticeRepository.add(reservationId, slotId, memberId, type.name(), status.name(), LocalDateTime.now(clock));
        events.publishEvent(new NoticesChanged(memberId));
    }

    public Page<NoticeResponse> list(Long memberId, Pageable pageable) {
        Page<Notice> notices = noticeRepository.findByMemberId(memberId, pageable);
        Map<Long, Long> refunds = refunds(notices.getContent());
        return notices.map(notice -> toResponse(notice, refunds));
    }

    public UnreadNotices unread(Long memberId) {
        long count = noticeRepository.countByMemberIdAndReadAtIsNull(memberId);
        if (count == 0) return new UnreadNotices(0, null);
        return new UnreadNotices(count, noticeRepository.findFirstByMemberIdAndReadAtIsNullOrderByIdDesc(memberId)
                .map(notice -> toResponse(notice, refunds(List.of(notice)))).orElse(null));
    }

    public void read(Long memberId, Long upTo) {
        // 다른 탭과 휴대폰의 숫자도 함께 줄어들게 알린다
        if (noticeRepository.markRead(memberId, upTo, LocalDateTime.now(clock)) > 0) events.publishEvent(new NoticesChanged(memberId));
    }

    private NoticeResponse toResponse(Notice notice, Map<Long, Long> refunds) {
        Reservation reservation = notice.getReservation();
        long refund = reservation == null ? 0 : refunds.getOrDefault(reservation.getId(), 0L);
        return new NoticeResponse(notice.getId(), notice.getType(), headline(notice), guide(notice, refund), link(notice),
                notice.getReadAt() != null, notice.getCreatedAt());
    }

    // 예약 번호 → 돌려준 금액. 환불 알림이 없으면 조회하지 않는다
    private Map<Long, Long> refunds(List<Notice> notices) {
        List<Long> reservationIds = notices.stream().filter(n -> n.getType() == NoticeType.REFUNDED)
                .map(n -> n.getReservation().getId()).toList();
        if (reservationIds.isEmpty()) return Map.of();
        return paymentRepository.findRefunds(reservationIds).stream()
                .collect(Collectors.toMap(PaymentRepository.Refund::getReservationId, PaymentRepository.Refund::getAmount));
    }

    // 방문 전날 10시부터. 저녁에 보내면 24시간이 남지 않아 전액 환불로 취소할 기회가 없는 손님이 많다.
    // 한 번만 돌면 그때 서버가 꺼져 있던 날은 통째로 빠지므로 20시까지 매시간 빠진 예약을 찾는다
    @Scheduled(cron = "${schedule.visit-reminders}")
    public void createVisitReminders() {
        LocalDate today = LocalDate.now(clock);
        for (Long reservationId : noticeRepository.findReservationsToRemind(today.plusDays(1), today.atStartOfDay())) {
            add(reservationId, NoticeType.VISIT_REMINDER);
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
        boolean started = !now.isBefore(notice.slot().startsAt());
        boolean outdated = switch (notice.getType()) {
            case VISIT_REMINDER -> started || notice.getReservation().getStatus() != ReservationStatus.CONFIRMED;
            case VACANCY -> started || now.isAfter(notice.getCreatedAt().plusMinutes(VACANCY_MAIL_MINUTES));
            default -> false;
        };
        if (outdated || !notice.getMember().hasMailbox()) return NoticeStatus.SKIPPED;
        try {
            mailSender.send(message(notice));
            return NoticeStatus.SENT;
        } catch (RuntimeException e) {
            // 하나가 실패해도 나머지는 계속 보낸다
            int attempts = notice.getAttempts() + 1;
            log.error("메일 보내기 실패: 알림 {}, {}/{}번째", notice.getId(), attempts, MAX_ATTEMPTS, e);
            return attempts < MAX_ATTEMPTS ? NoticeStatus.PENDING : NoticeStatus.FAILED;
        }
    }

    private SimpleMailMessage message(Notice notice) {
        Reservation reservation = notice.getReservation();
        Store store = notice.slot().getStore();
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(notice.getMember().getEmail());
        message.setSubject(headline(notice));
        message.setText("""
                %s님, %s.

                식당: %s
                주소: %s
                전화: %s
                시간: %s%s

                %s

                %s: %s%s
                """.formatted(notice.getMember().getName(), notice.getType().getTitle(), store.getName(), store.getAddress(), store.getPhone(),
                notice.slot().startsAt().format(VISIT_TIME), reservation == null ? "" : "\n인원: %d명".formatted(reservation.getPartySize()),
                guide(notice, 0), reservation == null ? "예약하기" : "내 예약 보기", baseUrl, link(notice)));
        return message;
    }

    private String headline(Notice notice) {
        TimeSlot slot = notice.slot();
        return "%s %s %s".formatted(slot.getStore().getName(), slot.startsAt().format(VISIT_TIME), notice.getType().getTitle());
    }

    // 알림을 눌렀을 때 갈 곳. 빈자리는 빨리 잡아야 하므로 바로 예약 화면으로
    private String link(Notice notice) {
        TimeSlot slot = notice.slot();
        return notice.getType() == NoticeType.VACANCY
                ? "/stores/%d?date=%s".formatted(slot.getStore().getId(), slot.getSlotDate()) : "/reservations";
    }

    private String guide(Notice notice, long refund) {
        Reservation reservation = notice.getReservation();
        return switch (notice.getType()) {
            case VISIT_REMINDER -> """
                    못 오시게 되면 미리 취소해 주세요. 방문 24시간 전까지는 예약금을 모두, 그 뒤에는 절반을 돌려드려요.
                    취소하지 않고 오지 않으시면 예약금을 돌려드릴 수 없어요.""";
            case STORE_CANCELED -> "결제하신 예약금 %,d원은 모두 돌려드려요.".formatted(reservation.getDepositAmount());
            case CONFIRMED -> "예약금 %,d원을 결제했어요. 방문 24시간 전까지 취소하면 모두 돌려드려요.".formatted(reservation.getDepositAmount());
            case REFUNDED -> "%,d원을 결제하신 카카오페이로 돌려드렸어요.".formatted(refund);
            case VACANCY -> "먼저 예약하는 분이 자리를 잡아요. 그사이 다시 마감됐다면 알림을 또 신청할 수 있어요.";
        };
    }
}

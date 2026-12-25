package com.reservation.payment;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import com.reservation.global.error.BusinessException;
import com.reservation.global.error.ErrorCode;
import com.reservation.notice.NoticeService;
import com.reservation.notice.NoticeType;
import com.reservation.reservation.Reservation;
import com.reservation.reservation.ReservationService;
import com.reservation.reservation.ReservationStatus;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Limit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

// 카카오페이 호출과 DB 기록의 순서를 맡는다. 이 클래스에는 @Transactional을 붙이지 않는다:
// 외부 응답을 기다리는 동안(최대 15초) DB 커넥션과 락을 붙잡으면 다른 예약까지 멈춘다
@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentService {

    // 승인·환불을 맡은 쪽이 이 시간 넘게 소식이 없으면 멈춘 것으로 본다.
    // 정상 처리는 카카오페이 호출 두 번(연결 3초 + 응답 15초씩)이라 길어도 36초 → 아직 일하는 중인 것을 가로채지 않는다
    static final Duration STALE_AFTER = Duration.ofMinutes(2);
    // 2분부터 두 배씩 기다린다. 마지막 시도까지 약 17시간이라 카카오페이가 하루 가까이 멈춰도 환불된다
    static final int MAX_REFUND_ATTEMPTS = 10;
    // 결제됐는지 이만큼 물어봐도 답을 못 들으면 운영자에게 넘긴다. 예약은 이미 만료됐으므로 돈을 받았다면 돌려줘야 한다
    static final Duration APPROVAL_GIVE_UP = Duration.ofDays(1);
    private static final Limit BATCH = Limit.of(20);

    private final PaymentClient paymentClient;
    private final PaymentRepository paymentRepository;
    private final ReservationService reservationService;
    private final NoticeService noticeService;
    private final Clock clock;

    public PaymentReadyResponse prepare(Long memberId, Long reservationId) {
        Reservation reservation = reservationService.getPayable(memberId, reservationId);
        String orderId = UUID.randomUUID().toString();
        PaymentClient.Ready ready;
        try {
            ready = paymentClient.ready(orderId, memberId, reservation.getDepositAmount());
        } catch (PaymentClientException e) {
            log.error("결제 준비 실패: 예약 {}", reservationId, e);
            throw new BusinessException(ErrorCode.PAYMENT_UNAVAILABLE, "예약 " + reservationId);
        }
        paymentRepository.save(Payment.ready(reservation, orderId, ready.tid()));
        return new PaymentReadyResponse(orderId, ready.redirectPcUrl(), ready.redirectMobileUrl());
    }

    // 결과는 돌려주지 않고 DB에 남긴다. 화면은 DB의 상태를 읽어 보여준다
    public void approve(String orderId, String pgToken) {
        Payment payment = get(orderId);
        Reservation reservation = payment.getReservation();
        LocalDateTime now = now();

        // 이미 만료·취소된 예약이면 승인하지 않는다 (승인 후 환불보다 처음부터 돈을 안 받는 편이 낫다)
        if (reservation.effectiveStatus(now) != ReservationStatus.HOLD) {
            paymentRepository.changeStatus(payment.getId(), PaymentStatus.READY, PaymentStatus.FAILED, now);
            return;
        }
        // 콜백이 두 번 와도(새로고침 등) READY → APPROVING에 성공한 한 요청만 카카오페이를 부른다
        if (paymentRepository.changeStatus(payment.getId(), PaymentStatus.READY, PaymentStatus.APPROVING, now) == 0) {
            return;
        }
        LocalDateTime approvedAt;
        try {
            approvedAt = paymentClient.approve(payment.getTid(), orderId, reservation.getMember().getId(),
                    payment.getAmount(), pgToken);
        } catch (PaymentClientException e) {
            if (e.isRejected()) {
                log.warn("결제 승인 거절: 결제 {}, {}", payment.getId(), e.getMessage());
                paymentRepository.changeStatus(payment.getId(), PaymentStatus.APPROVING, PaymentStatus.FAILED, now());
            } else {
                // 결과를 모르면 APPROVING으로 남겨 둔다. finishPending()이 카카오페이에 물어보고 마무리한다
                log.error("결제 승인 결과를 알 수 없음: 결제 {}", payment.getId(), e);
            }
            return;
        }
        reservationService.confirmPaid(payment, approvedAt);
    }

    // 손님이 결제 창을 닫았거나 결제에 실패했다. 예약은 HOLD로 남아 있어 만료 전이면 다시 결제할 수 있다
    public void abandon(String orderId) {
        paymentRepository.changeStatus(get(orderId).getId(), PaymentStatus.READY, PaymentStatus.FAILED, now());
    }

    public Map<Long, PaymentRepository.Refund> refunds(List<Long> reservationIds) {
        return paymentRepository.findRefunds(reservationIds).stream()
                .collect(Collectors.toMap(PaymentRepository.Refund::getReservationId, refund -> refund));
    }

    public Payment get(String orderId) {
        return paymentRepository.findByOrderId(orderId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "결제 " + orderId));
    }

    // 환불 대기, 그리고 승인·환불 도중 멈춘 결제를 끝까지 처리한다. 할 일이 메모리가 아니라 DB에 있어서 서버가 꺼졌다 켜져도 이어진다.
    // 서버가 여러 대여도 조건부 UPDATE로 맡은 한 대만 처리한다
    @Scheduled(cron = "${schedule.finish-payments}")
    public void finishPending() {
        LocalDateTime start = now();
        for (Payment payment : paymentRepository.findUnfinished(start, start.minus(STALE_AFTER), BATCH)) {
            try {
                switch (payment.getStatus()) {
                    case APPROVING -> recoverApproval(payment);
                    case REFUND_PENDING, REFUNDING -> refund(payment);
                    default -> throw new IllegalStateException("뒤처리 대상이 아닌 상태: " + payment.getStatus());
                }
            } catch (RuntimeException e) {
                // 하나가 실패해도 나머지는 계속한다. 실패한 것은 나중에 다시 시도한다
                log.error("결제 뒤처리 실패: 결제 {}, 상태 {}", payment.getId(), payment.getStatus(), e);
            }
        }
    }

    // 승인 요청을 보냈지만 결과를 못 들은 결제. 짐작하지 않고 카카오페이의 기록을 따른다
    private void recoverApproval(Payment payment) {
        if (!claimStale(payment)) return;
        PaymentClient.Order order;
        try {
            order = paymentClient.getOrder(payment.getTid());
        } catch (RuntimeException e) {
            LocalDateTime now = now();
            if (!now.isBefore(payment.getCreatedAt().plus(APPROVAL_GIVE_UP))
                    && paymentRepository.stopApproval(payment.getId(), cut("결제됐는지 확인하지 못함. " + e.getMessage()), now) == 1) {
                log.error("하루 동안 결제됐는지 확인하지 못해 멈춤. 카카오페이 기록 확인 필요: 결제 {}", payment.getId());
            }
            throw e;
        }
        if (order.paid()) {
            reservationService.confirmPaid(payment, order.approvedAt());
        } else {
            paymentRepository.changeStatus(payment.getId(), PaymentStatus.APPROVING, PaymentStatus.FAILED, now());
        }
    }

    private void refund(Payment payment) {
        LocalDateTime now = now();
        int attempt = payment.getRefundAttempts() + 1;
        LocalDateTime retryAt = now.plus(STALE_AFTER.multipliedBy(1L << payment.getRefundAttempts()));
        if (paymentRepository.claimRefund(payment.getId(), retryAt, now) == 0) return;

        try {
            // 지난번 환불 요청이 성공했는데 응답만 못 받았을 수 있다. 그대로 다시 보내면 50% 환불이 두 번 나가 전액이 된다
            PaymentClient.Order order = paymentClient.getOrder(payment.getTid());
            // 확인하지 못해 넘어온 결제(stopApproval)를 다시 물어보니 돈이 나간 적이 없다. 돌려줄 것도, 알릴 것도 없다
            if (payment.getApprovedAt() == null && !order.paid() && order.canceledAmount() == 0) {
                paymentRepository.markNeverPaid(payment.getId(), now());
                log.info("결제되지 않은 것을 확인: 결제 {}", payment.getId());
                return;
            }
            if (order.canceledAmount() == 0) {
                paymentClient.cancel(payment.getTid(), payment.getRefundAmount());
            }
        } catch (RuntimeException e) {
            boolean stop = attempt >= MAX_REFUND_ATTEMPTS;
            paymentRepository.failRefund(payment.getId(), stop ? PaymentStatus.REFUND_FAILED : PaymentStatus.REFUNDING, cut(String.valueOf(e.getMessage())), now());
            if (stop) {
                log.error("환불 {}번 실패로 멈춤. 카카오페이 기록 확인 필요: 결제 {}, {}원", attempt, payment.getId(), payment.getRefundAmount());
            }
            throw e;
        }
        // 알림을 먼저 적는다. 반대로 하면 그 사이 서버가 꺼졌을 때 환불은 끝난 일이 되어 알림을 영영 잊는다.
        // 이 순서면 다시 시도할 때 한 번 더 넣는데, 같은 알림은 한 건만 남는다
        noticeService.add(payment.getReservation().getId(), NoticeType.REFUNDED);
        paymentRepository.markRefunded(payment.getId(), payment.refundedStatus(), now());
        log.info("환불 완료: 결제 {}, {}원", payment.getId(), payment.getRefundAmount());
    }

    private String cut(String message) {
        return message.substring(0, Math.min(message.length(), 500)); // refund_error 칸의 길이
    }

    private boolean claimStale(Payment payment) {
        LocalDateTime now = now();
        return paymentRepository.claimStale(payment.getId(), payment.getStatus(), now.minus(STALE_AFTER), now) == 1;
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }
}

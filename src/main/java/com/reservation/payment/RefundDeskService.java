package com.reservation.payment;

import java.time.Clock;
import java.time.LocalDateTime;

import com.reservation.global.error.BusinessException;
import com.reservation.global.error.ErrorCode;
import com.reservation.notice.NoticeService;
import com.reservation.notice.NoticeType;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// 자동 환불이 멈춘 결제를 운영자가 처리한다. 여기서는 카카오페이를 부르지 않는다:
// 다시 환불하기는 상태만 되돌리고, 실제 환불은 이미 돌려줬는지부터 확인하는 PaymentService.finishPending()이 한다
@Slf4j
@Service
@RequiredArgsConstructor
public class RefundDeskService {

    private final PaymentRepository paymentRepository;
    private final NoticeService noticeService;
    private final Clock clock;

    @Transactional(readOnly = true)
    public Page<RefundCase> list(Pageable pageable) {
        return paymentRepository.findTroubledRefunds(pageable).map(RefundCase::from);
    }

    @Transactional
    public void retry(Long adminId, Long paymentId) {
        get(paymentId);
        requireChanged(paymentRepository.retryRefund(paymentId, LocalDateTime.now(clock)), paymentId);
        log.info("환불 다시 시도: 결제 {}, 운영자 {}", paymentId, adminId);
    }

    @Transactional
    public void completeManually(Long adminId, Long paymentId, String note) {
        Payment payment = get(paymentId);
        Long reservationId = payment.getReservation().getId();
        PaymentStatus done = payment.refundedStatus();
        requireChanged(paymentRepository.completeRefundManually(paymentId, done, note, adminId, LocalDateTime.now(clock)), paymentId);
        noticeService.add(reservationId, NoticeType.REFUNDED);
        log.info("환불 직접 처리: 결제 {}, 운영자 {}", paymentId, adminId);
    }

    private Payment get(Long paymentId) {
        return paymentRepository.findById(paymentId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "결제 " + paymentId));
    }

    // 두 운영자가 동시에 누르거나, 멈추지 않은 환불에 요청한 경우
    private void requireChanged(int changed, Long paymentId) {
        if (changed == 0) throw new BusinessException(ErrorCode.INVALID_STATUS_TRANSITION, "멈춘 환불이 아님: 결제 " + paymentId);
    }
}

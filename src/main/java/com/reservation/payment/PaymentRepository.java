package com.reservation.payment;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

// 결제 상태도 예약처럼 조건부 UPDATE로만 바꾼다. 바뀐 행이 1이면 "내가 맡았다", 0이면 다른 요청·서버가 먼저 처리한 것.
// @Transactional: 외부 호출 사이사이에 짧게 하나씩 커밋하기 위함. 바깥 트랜잭션이 있으면 거기에 참여한다
public interface PaymentRepository extends JpaRepository<Payment, Long> {

    long countByStatus(PaymentStatus status);

    // 돈이 아직 움직이고 있는 결제가 있나 (탈퇴하면 환불을 알릴 방법이 없다)
    @Query("""
            select count(p) > 0 from Payment p
            where p.reservation.member.id = :memberId
              and p.status in (com.reservation.payment.PaymentStatus.APPROVING, com.reservation.payment.PaymentStatus.REFUND_PENDING,
                               com.reservation.payment.PaymentStatus.REFUNDING, com.reservation.payment.PaymentStatus.REFUND_FAILED)
            """)
    boolean existsUnfinishedByMember(@Param("memberId") Long memberId);

    @Query("select p from Payment p join fetch p.reservation where p.orderId = :orderId")
    Optional<Payment> findByOrderId(@Param("orderId") String orderId);

    Optional<Payment> findByReservationIdAndStatus(Long reservationId, PaymentStatus status);

    // 여러 예약의 환불 금액을 한 번에 (예약마다 조회하는 N+1 방지). 환불이 없는 예약은 결과에 나오지 않는다
    @Query("""
            select p.reservation.id as reservationId, sum(p.refundAmount) as amount, sum(p.canceledAmount) as refunded,
                   sum(case when p.status = com.reservation.payment.PaymentStatus.REFUND_FAILED then 1 else 0 end) as failed
            from Payment p
            where p.reservation.id in :reservationIds and p.refundAmount > 0
            group by p.reservation.id
            """)
    List<Refund> findRefunds(@Param("reservationIds") List<Long> reservationIds);

    // amount: 돌려주기로 한 금액, refunded: 실제로 돌려준 금액, failed: 여러 번 실패해 멈춘 환불 수
    interface Refund {
        Long getReservationId();

        long getAmount();

        long getRefunded();

        long getFailed();
    }

    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update Payment p set p.status = :to, p.updatedAt = :now where p.id = :id and p.status = :from")
    int changeStatus(@Param("id") Long id, @Param("from") PaymentStatus from, @Param("to") PaymentStatus to,
                     @Param("now") LocalDateTime now);

    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update Payment p
            set p.status = com.reservation.payment.PaymentStatus.APPROVED, p.approvedAt = :approvedAt, p.updatedAt = :now
            where p.id = :id and p.status = com.reservation.payment.PaymentStatus.APPROVING
            """)
    int markApproved(@Param("id") Long id, @Param("approvedAt") LocalDateTime approvedAt, @Param("now") LocalDateTime now);

    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update Payment p
            set p.status = com.reservation.payment.PaymentStatus.REFUND_PENDING, p.refundAmount = :refundAmount,
                p.nextRefundAt = :now, p.updatedAt = :now
            where p.id = :id and p.status = com.reservation.payment.PaymentStatus.APPROVED
            """)
    int requestRefund(@Param("id") Long id, @Param("refundAmount") int refundAmount, @Param("now") LocalDateTime now);

    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update Payment p
            set p.status = :to, p.canceledAmount = p.refundAmount, p.canceledAt = :now, p.updatedAt = :now
            where p.id = :id and p.status = com.reservation.payment.PaymentStatus.REFUNDING
            """)
    int markRefunded(@Param("id") Long id, @Param("to") PaymentStatus to, @Param("now") LocalDateTime now);

    // 환불을 맡는다. 다음 시도 시각을 미리 미뤄 두어 다른 서버가 동시에 환불하지 않고, 내가 멈춰도 그때 다시 시도된다
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update Payment p
            set p.status = com.reservation.payment.PaymentStatus.REFUNDING, p.refundAttempts = p.refundAttempts + 1,
                p.nextRefundAt = :retryAt, p.updatedAt = :now
            where p.id = :id and p.nextRefundAt <= :now
              and p.status in (com.reservation.payment.PaymentStatus.REFUND_PENDING, com.reservation.payment.PaymentStatus.REFUNDING)
            """)
    int claimRefund(@Param("id") Long id, @Param("retryAt") LocalDateTime retryAt, @Param("now") LocalDateTime now);

    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update Payment p set p.status = :to, p.refundError = :error, p.updatedAt = :now
            where p.id = :id and p.status = com.reservation.payment.PaymentStatus.REFUNDING
            """)
    int failRefund(@Param("id") Long id, @Param("to") PaymentStatus to, @Param("error") String error, @Param("now") LocalDateTime now);

    // 결제됐는지 끝내 모르는 것. 돈을 받았을 수 있으므로 전액을 "돌려줄 돈"으로 적어 멈춘 환불과 함께 운영자가 처리한다
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update Payment p
            set p.status = com.reservation.payment.PaymentStatus.REFUND_FAILED, p.refundAmount = p.amount, p.refundError = :error, p.updatedAt = :now
            where p.id = :id and p.status = com.reservation.payment.PaymentStatus.APPROVING
            """)
    int stopApproval(@Param("id") Long id, @Param("error") String error, @Param("now") LocalDateTime now);

    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update Payment p
            set p.status = com.reservation.payment.PaymentStatus.FAILED, p.refundAmount = 0, p.updatedAt = :now
            where p.id = :id and p.status = com.reservation.payment.PaymentStatus.REFUNDING and p.approvedAt is null
            """)
    int markNeverPaid(@Param("id") Long id, @Param("now") LocalDateTime now);

    // 처음부터 다시 센다. 이유는 지우지 않아 끝날 때까지 운영자 목록에 남는다
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update Payment p
            set p.status = com.reservation.payment.PaymentStatus.REFUND_PENDING, p.refundAttempts = 0,
                p.nextRefundAt = :now, p.updatedAt = :now
            where p.id = :id and p.status = com.reservation.payment.PaymentStatus.REFUND_FAILED
            """)
    int retryRefund(@Param("id") Long id, @Param("now") LocalDateTime now);

    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update Payment p
            set p.status = :to, p.canceledAmount = p.refundAmount, p.canceledAt = :now, p.updatedAt = :now,
                p.refundNote = :note, p.refundHandledBy = :adminId
            where p.id = :id and p.status = com.reservation.payment.PaymentStatus.REFUND_FAILED
            """)
    int completeRefundManually(@Param("id") Long id, @Param("to") PaymentStatus to, @Param("note") String note,
                               @Param("adminId") Long adminId, @Param("now") LocalDateTime now);

    // 멈췄거나, 실패해서 다시 시도하는 환불. 사람이 봐야 하는 멈춘 것이 먼저, 그 안에서는 pageable의 순서. 화면에 쓰는 가게와 손님까지 한 번에 읽는다 (N+1 방지)
    @Query(value = """
            select p from Payment p join fetch p.reservation r join fetch r.member join fetch r.timeSlot t join fetch t.store
            where p.status = com.reservation.payment.PaymentStatus.REFUND_FAILED
               or (p.status in (com.reservation.payment.PaymentStatus.REFUND_PENDING, com.reservation.payment.PaymentStatus.REFUNDING)
                   and p.refundError is not null)
            order by case when p.status = com.reservation.payment.PaymentStatus.REFUND_FAILED then 0 else 1 end
            """, countQuery = """
            select count(p) from Payment p
            where p.status = com.reservation.payment.PaymentStatus.REFUND_FAILED
               or (p.status in (com.reservation.payment.PaymentStatus.REFUND_PENDING, com.reservation.payment.PaymentStatus.REFUNDING)
                   and p.refundError is not null)
            """)
    Page<Payment> findTroubledRefunds(Pageable pageable);

    // 승인하다 멈춘 결제를 이어받는다. updatedAt을 지금으로 바꿔 다른 서버가 동시에 이어받지 못하게 한다
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update Payment p set p.updatedAt = :now where p.id = :id and p.status = :status and p.updatedAt <= :staleBefore")
    int claimStale(@Param("id") Long id, @Param("status") PaymentStatus status,
                   @Param("staleBefore") LocalDateTime staleBefore, @Param("now") LocalDateTime now);

    // 뒤처리할 결제: 시도할 때가 된 환불, 또는 승인 도중 멈춘 것. idx_payments_status_updated 인덱스를 위한 조건
    @Query("""
            select p from Payment p
            where (p.status in (com.reservation.payment.PaymentStatus.REFUND_PENDING, com.reservation.payment.PaymentStatus.REFUNDING)
                   and p.nextRefundAt <= :now)
               or (p.status = com.reservation.payment.PaymentStatus.APPROVING and p.updatedAt <= :staleBefore)
            order by p.updatedAt
            """)
    List<Payment> findUnfinished(@Param("now") LocalDateTime now, @Param("staleBefore") LocalDateTime staleBefore, Limit limit);
}

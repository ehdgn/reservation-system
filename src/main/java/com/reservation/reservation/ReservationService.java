package com.reservation.reservation;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import com.reservation.global.error.BusinessException;
import com.reservation.global.error.ErrorCode;
import com.reservation.member.Member;
import com.reservation.member.MemberRepository;
import com.reservation.member.Role;
import com.reservation.notice.NoticeService;
import com.reservation.notice.NoticeType;
import com.reservation.payment.Payment;
import com.reservation.payment.PaymentRepository;
import com.reservation.payment.PaymentStatus;
import com.reservation.payment.RefundPolicy;
import com.reservation.slot.TimeSlot;
import com.reservation.slot.SlotService;
import com.reservation.store.Store;
import com.reservation.store.StoreRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

// 예약 상태를 바꾸는 쓰기는 모두 이 서비스를 거친다 (CLAUDE.md: 쓰기는 한 곳에서)
@Slf4j
@Service
@RequiredArgsConstructor
public class ReservationService {

    private final ReservationRepository reservationRepository;
    private final SlotService slotService;
    private final MemberRepository memberRepository;
    private final StoreRepository storeRepository;
    private final PaymentRepository paymentRepository;
    private final NoticeService noticeService;
    private final Clock clock;

    // READ_COMMITTED: 회원 락을 기다린 뒤, 먼저 끝난 요청이 만든 예약을 볼 수 있어야 한다 (기본값은 옛 데이터를 보여준다. penalizeNoShow 주석 참고)
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Long hold(Long memberId, Long slotId, int partySize) {
        LocalDateTime now = LocalDateTime.now(clock);

        // 이용 시간이 겹치는 슬롯 행을 잠근 뒤 확인한다. 락 없이 "확인 → INSERT"를 하면 동시에 같은 값을 읽고 정원을 넘긴다 (2주차 실험).
        // 중복 예약 확인도 이 락 안에서 해야 같은 회원의 동시 요청 두 개가 둘 다 통과하지 않는다
        List<TimeSlot> stay = slotService.lockStay(slotId);
        TimeSlot slot = stay.getFirst();
        Store store = slot.getStore();

        if (!now.isBefore(slot.startsAt())) {
            throw new BusinessException(ErrorCode.SLOT_CLOSED, "슬롯 시작 " + slot.startsAt());
        }
        // 시간대를 만든 뒤에 휴무일을 정했을 수 있어 예약할 때 확인한다
        if (store.isClosedOn(slot.getSlotDate())) {
            throw new BusinessException(ErrorCode.STORE_CLOSED, "휴무일 " + slot.getSlotDate());
        }
        LocalDateTime opensAt = store.bookingOpensAt(slot.getSlotDate());
        if (now.isBefore(opensAt)) {
            throw new BusinessException(ErrorCode.BOOKING_NOT_OPEN, "예약 오픈 " + opensAt);
        }
        if (partySize > store.getMaxPartySize()) {
            throw new BusinessException(ErrorCode.PARTY_SIZE_EXCEEDED, "최대 " + store.getMaxPartySize() + "명, 요청 " + partySize + "명");
        }
        if (reservationRepository.existsActiveByMemberAndSlot(memberId, slotId, now)) {
            throw new BusinessException(ErrorCode.DUPLICATE_RESERVATION, "회원 " + memberId + ", 슬롯 " + slotId);
        }
        int remaining = slotService.remaining(stay, now);
        if (partySize > remaining) {
            throw new BusinessException(ErrorCode.SLOT_FULL, "slot=" + slotId + ", 남은 자리=" + remaining + ", 요청=" + partySize);
        }

        // 회원 행을 잠가, 같은 손님이 다른 시간대를 동시에 눌러도 한 줄로 세운다. 슬롯 락은 시간대마다 따로라 이 경우를 막지 못한다
        Member member = memberRepository.findByIdForUpdate(memberId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "회원 " + memberId));
        // 어차피 읽는 회원 정보로 마지막에 확인한다. 앞에서 확인하면 자리가 없어 거절될 요청도 슬롯 락을 쥔 채 조회가 하나 늘어난다
        if (member.isRestricted(now)) {
            throw new BusinessException(ErrorCode.RESERVATION_RESTRICTED, "제한 해제 " + member.getRestrictedUntil());
        }
        if (reservationRepository.existsUnpaidByMember(memberId, now)) {
            throw new BusinessException(ErrorCode.UNPAID_RESERVATION_EXISTS, "회원 " + memberId);
        }
        // 한 사람이 겹치는 시간을 여러 개 잡아 되팔지 못하게 한다. 한 번에 두 곳에 있을 수 없으므로 다른 가게의 예약도 본다.
        // 결제 전 예약은 바로 위에서 막았으니 확정된 것만 보면 된다
        if (reservationRepository.findConfirmedSlots(memberId, slot.getSlotDate()).stream().anyMatch(slot::overlaps)) {
            throw new BusinessException(ErrorCode.OVERLAPPING_RESERVATION, "회원 " + memberId + ", 슬롯 " + slotId);
        }
        return reservationRepository.save(Reservation.hold(member, slot, partySize, now)).getId();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED) // hold()를 직접 부르므로 hold()의 설정이 적용되지 않는다
    public ReservationResponse create(Long memberId, CreateReservationRequest request) {
        Long id = hold(memberId, request.slotId(), request.partySize());
        return ReservationResponse.from(findWithSlotAndStore(id), LocalDateTime.now(clock));
    }

    // 예약한 손님 본인 또는 해당 가게 사장님만 볼 수 있다 (리소스 소유자 확인)
    @Transactional(readOnly = true)
    public ReservationResponse get(Long loginMemberId, Long reservationId) {
        Reservation reservation = findWithSlotAndStore(reservationId);
        if (!isCustomer(reservation, loginMemberId) && !isStoreOwner(reservation, loginMemberId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "예약 " + reservationId);
        }
        return ReservationResponse.from(reservation, LocalDateTime.now(clock));
    }

    @Transactional(readOnly = true)
    public Page<ReservationResponse> myReservations(Long memberId, Pageable pageable) {
        LocalDateTime now = LocalDateTime.now(clock);
        return reservationRepository.findByMemberId(memberId, pageable).map(r -> ReservationResponse.from(r, now));
    }

    @Transactional(readOnly = true)
    public List<StoreReservationResponse> storeReservations(Long ownerId, Long storeId, LocalDate date) {
        Store store = storeRepository.findById(storeId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "가게 " + storeId));
        if (!store.getOwner().getId().equals(ownerId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "가게 " + storeId + "의 사장님이 아닙니다");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        return reservationRepository.findByStoreAndDate(storeId, date).stream()
                .map(r -> StoreReservationResponse.from(r, now))
                .toList();
    }

    // 가게 번호 → 오늘 오는 손님. 손님이 없는 가게는 들어 있지 않다
    @Transactional(readOnly = true)
    public Map<Long, ReservationRepository.StoreVisits> todayVisits(Long ownerId) {
        return reservationRepository.countVisitsByOwner(ownerId, LocalDate.now(clock)).stream()
                .collect(Collectors.toMap(ReservationRepository.StoreVisits::getStoreId, visits -> visits));
    }

    // 취소·방문·노쇼는 자리를 늘리지 않으므로 슬롯 락 대신 조건부 UPDATE로 동시 변경을 막는다 (PLAN.md 4장).
    // 예: 손님 취소와 사장님 노쇼가 동시에 오면 먼저 바꾼 쪽만 성공하고 나머지는 0건 → 409.
    // READ_COMMITTED인 이유는 penalizeNoShow 주석 참고
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ReservationResponse changeStatus(Long loginMemberId, Long reservationId, ReservationStatus target) {
        LocalDateTime now = LocalDateTime.now(clock);
        Reservation reservation = findWithSlotAndStore(reservationId);

        ReservationTransitionPolicy.check(reservation.effectiveStatus(now), target,
                isCustomer(reservation, loginMemberId), isStoreOwner(reservation, loginMemberId),
                now, reservation.getTimeSlot().startsAt());

        boolean byStore = isStoreOwner(reservation, loginMemberId);
        Role canceledBy = target != ReservationStatus.CANCELED ? null : byStore ? Role.OWNER : Role.CUSTOMER;
        int updated = reservationRepository.changeStatus(reservationId, reservation.getStatus(), target, canceledBy, now);
        if (updated == 0) {
            throw new BusinessException(ErrorCode.INVALID_STATUS_TRANSITION, "다른 요청이 먼저 상태를 바꿨습니다");
        }
        // 예약 취소와 "환불할 것" 기록을 한 트랜잭션에 묶는다. 카카오페이 호출은 PaymentService.finishPending()이 뒤에서 한다.
        // 여기서 바로 환불을 부르면, 환불은 됐는데 취소가 롤백되거나 취소만 되고 환불을 잊는 일이 생긴다
        if (target == ReservationStatus.CANCELED) {
            // 가게 사정으로 취소하면 언제든 전액. 손님 잘못이 아닌데 절반을 잃으면 안 된다
            paymentRepository.findByReservationIdAndStatus(reservationId, PaymentStatus.APPROVED).ifPresent(payment ->
                    paymentRepository.requestRefund(payment.getId(), byStore ? payment.getAmount()
                            : RefundPolicy.refundAmount(payment.getAmount(), now, reservation.getTimeSlot().startsAt()), now));
            // 환불처럼 "보낼 것"만 적는다. 메일은 NoticeService.sendPending()이 보낸다
            if (byStore) noticeService.add(reservationId, NoticeType.STORE_CANCELED);
        }
        if (target == ReservationStatus.NO_SHOW) {
            penalizeNoShow(reservation, now);
        }
        if (reservation.getStatus() == ReservationStatus.NO_SHOW) {
            recalculateRestriction(reservation.getMember().getId());
        }
        // 벌크 UPDATE 뒤에는 영속성 컨텍스트가 비워져 있어 다시 읽는다
        return ReservationResponse.from(findWithSlotAndStore(reservationId), now);
    }

    // 가게 두 곳이 같은 손님을 동시에 노쇼로 처리하면, 서로의 커밋 전 변경을 못 봐서 둘 다 "1번째"로 세고 제한이 빠진다.
    // 그래서 회원 행을 잠가 한 줄로 세우고, 뒤에 온 쪽이 앞의 결과를 볼 수 있게 READ_COMMITTED로 센다
    // (기본값 REPEATABLE READ는 락을 얻은 뒤에도 트랜잭션을 시작할 때의 옛 데이터를 보여준다)
    private void penalizeNoShow(Reservation reservation, LocalDateTime now) {
        LocalDate from = NoShowPolicy.countedFrom(now);
        if (reservation.getTimeSlot().getSlotDate().isBefore(from)) return; // 오래된 예약을 늦게 처리한 것. 이미 받은 벌을 다시 시작시키지 않는다

        Long memberId = reservation.getMember().getId();
        Member member = memberRepository.findByIdForUpdate(memberId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "회원 " + memberId));
        if (NoShowPolicy.isRestricted(reservationRepository.countNoShowsSince(memberId, from))) {
            member.restrictUntil(NoShowPolicy.restrictedUntil(now));
            log.info("노쇼 누적으로 예약 제한: 회원 {}, {}까지", memberId, member.getRestrictedUntil());
        }
    }

    // 노쇼를 방문으로 고친 뒤 제한을 다시 계산한다. 회원 락과 READ_COMMITTED가 필요한 이유는 penalizeNoShow와 같다
    private void recalculateRestriction(Long memberId) {
        Member member = memberRepository.findByIdForUpdate(memberId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "회원 " + memberId));
        if (member.getRestrictedUntil() == null) return;
        member.restrictUntil(NoShowPolicy.restrictedUntil(reservationRepository.findNoShows(memberId)));
        log.info("노쇼 취소로 예약 제한 다시 계산: 회원 {}, {}", memberId, member.getRestrictedUntil());
    }

    // 결제를 시작할 수 있는 예약: 본인 것이고, 아직 만료되지 않은 HOLD
    @Transactional(readOnly = true)
    public Reservation getPayable(Long loginMemberId, Long reservationId) {
        Reservation reservation = findWithSlotAndStore(reservationId);
        if (!isCustomer(reservation, loginMemberId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "예약 " + reservationId);
        }
        ReservationStatus status = reservation.effectiveStatus(LocalDateTime.now(clock));
        if (status != ReservationStatus.HOLD) {
            throw new BusinessException(ErrorCode.INVALID_STATUS_TRANSITION, "결제 대기 중인 예약이 아닙니다: " + status);
        }
        return reservation;
    }

    // 카카오페이가 돈을 받은 뒤 부른다. 그 사이 예약이 만료·취소됐거나 다른 결제로 이미 확정됐으면 전액 환불로 넘긴다.
    // 예약 행을 먼저, 결제 행을 나중에 바꾼다 (취소와 같은 순서). 순서가 다르면 취소와 겹칠 때 데드락이 난다
    @Transactional
    public void confirmPaid(Payment payment, LocalDateTime approvedAt) {
        Long reservationId = payment.getReservation().getId();
        // 슬롯을 잠근 "뒤에" 시각을 읽는다. 먼저 읽으면 그 사이 만료 시각에 온 새 예약이 이 자리를 가져가도 모르고 확정해 초과 예약이 된다.
        // 예약 → 슬롯 순서로 잠근다: 다른 상태 변경도 예약을 바꾸면서 외래키 확인으로 슬롯을 잠그므로, 순서가 다르면 데드락이 난다
        Reservation reservation = reservationRepository.findByIdForUpdate(reservationId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "예약 " + reservationId));
        // 겹치는 시간대를 예약하는 손님도 막아야 하므로 hold와 똑같이 이용 시간 전체를 잠근다
        slotService.lockStay(reservation.getTimeSlot().getId());
        LocalDateTime now = LocalDateTime.now(clock);
        boolean confirmed = reservationRepository.changeStatus(
                reservationId, ReservationStatus.HOLD, ReservationStatus.CONFIRMED, null, now) == 1;
        if (paymentRepository.markApproved(payment.getId(), approvedAt, now) == 0) {
            throw new IllegalStateException("이미 다른 쪽이 처리한 결제입니다: " + payment.getId()); // 예약 확정도 함께 되돌린다
        }
        if (confirmed) {
            noticeService.add(reservationId, NoticeType.CONFIRMED);
        } else {
            log.warn("결제는 됐지만 예약을 확정할 수 없어 전액 환불: 예약 {}, 결제 {}", reservationId, payment.getId());
            paymentRepository.requestRefund(payment.getId(), payment.getAmount(), now);
        }
    }

    // 결제하지 않은 예약을 EXPIRED로 정리한다. 늦게 돌아도 자리는 만료 시각에 이미 풀려 있다 (유효 예약의 정의).
    // 한 건씩 따로 커밋하고 조건부 UPDATE라서, 서버 여러 대가 동시에 돌려도 안전하다
    @Scheduled(cron = "${schedule.expire-holds}")
    public void expireHolds() {
        LocalDateTime now = LocalDateTime.now(clock);
        int expired = 0;
        for (Long id : reservationRepository.findExpiredHoldIds(now, Limit.of(500))) {
            expired += reservationRepository.expireHold(id, now);
        }
        if (expired > 0) log.info("결제하지 않은 예약 {}건 만료", expired);
    }

    private Reservation findWithSlotAndStore(Long reservationId) {
        return reservationRepository.findWithSlotAndStore(reservationId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "예약 " + reservationId));
    }

    // 지연 로딩 객체여도 getId()는 추가 쿼리 없이 바로 나온다
    private boolean isCustomer(Reservation reservation, Long loginMemberId) {
        return reservation.getMember().getId().equals(loginMemberId);
    }

    private boolean isStoreOwner(Reservation reservation, Long loginMemberId) {
        return reservation.getTimeSlot().getStore().getOwner().getId().equals(loginMemberId);
    }
}

package com.reservation.reservation;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import com.reservation.global.error.BusinessException;
import com.reservation.global.error.ErrorCode;
import com.reservation.member.Member;
import com.reservation.member.MemberRepository;
import com.reservation.slot.TimeSlot;
import com.reservation.slot.TimeSlotRepository;
import com.reservation.store.Store;
import com.reservation.store.StoreRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// 예약 상태를 바꾸는 쓰기는 모두 이 서비스를 거친다 (CLAUDE.md: 쓰기는 한 곳에서)
@Service
@RequiredArgsConstructor
public class ReservationService {

    private final ReservationRepository reservationRepository;
    private final TimeSlotRepository timeSlotRepository;
    private final MemberRepository memberRepository;
    private final StoreRepository storeRepository;
    private final Clock clock;

    @Transactional
    public Long hold(Long memberId, Long slotId, int partySize) {
        LocalDateTime now = LocalDateTime.now(clock);

        // 슬롯 행을 잠근 뒤 확인한다. 락 없이 "확인 → INSERT"를 하면 동시에 같은 값을 읽고 정원을 넘긴다 (2주차 실험).
        // 중복 예약 확인도 이 락 안에서 해야 같은 회원의 동시 요청 두 개가 둘 다 통과하지 않는다
        TimeSlot slot = timeSlotRepository.findByIdForUpdate(slotId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "슬롯 " + slotId));
        Store store = slot.getStore();

        if (!now.isBefore(slot.startsAt())) {
            throw new BusinessException(ErrorCode.SLOT_CLOSED, "슬롯 시작 " + slot.startsAt());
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
        long used = reservationRepository.sumActivePartySize(slotId, now);
        if (used + partySize > slot.getCapacity()) {
            throw new BusinessException(ErrorCode.SLOT_FULL,
                    "slot=" + slotId + ", 정원=" + slot.getCapacity() + ", 사용=" + used + ", 요청=" + partySize);
        }

        Member member = memberRepository.findById(memberId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "회원 " + memberId));
        return reservationRepository.save(Reservation.hold(member, slot, partySize, now)).getId();
    }

    @Transactional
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

    // 취소·방문·노쇼는 자리를 늘리지 않으므로 슬롯 락 대신 조건부 UPDATE로 동시 변경을 막는다 (PLAN.md 4장).
    // 예: 손님 취소와 사장님 노쇼가 동시에 오면 먼저 바꾼 쪽만 성공하고 나머지는 0건 → 409
    @Transactional
    public ReservationResponse changeStatus(Long loginMemberId, Long reservationId, ReservationStatus target) {
        LocalDateTime now = LocalDateTime.now(clock);
        Reservation reservation = findWithSlotAndStore(reservationId);

        ReservationTransitionPolicy.check(reservation.effectiveStatus(now), target,
                isCustomer(reservation, loginMemberId), isStoreOwner(reservation, loginMemberId),
                now, reservation.getTimeSlot().startsAt());

        int updated = reservationRepository.changeStatus(reservationId, reservation.getStatus(), target, now);
        if (updated == 0) {
            throw new BusinessException(ErrorCode.INVALID_STATUS_TRANSITION, "다른 요청이 먼저 상태를 바꿨습니다");
        }
        // 벌크 UPDATE 뒤에는 영속성 컨텍스트가 비워져 있어 다시 읽는다
        return ReservationResponse.from(findWithSlotAndStore(reservationId), now);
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

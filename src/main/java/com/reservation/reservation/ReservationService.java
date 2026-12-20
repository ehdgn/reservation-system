package com.reservation.reservation;

import java.time.Clock;
import java.time.LocalDateTime;

import com.reservation.global.error.BusinessException;
import com.reservation.global.error.ErrorCode;
import com.reservation.member.Member;
import com.reservation.member.MemberRepository;
import com.reservation.slot.TimeSlot;
import com.reservation.slot.TimeSlotRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// 예약 상태를 바꾸는 쓰기는 모두 이 서비스를 거친다 (CLAUDE.md: 쓰기는 한 곳에서)
@Service
@RequiredArgsConstructor
public class ReservationService {

    private final ReservationRepository reservationRepository;
    private final TimeSlotRepository timeSlotRepository;
    private final MemberRepository memberRepository;
    private final Clock clock;

    @Transactional
    public Long hold(Long memberId, Long slotId, int partySize) {
        LocalDateTime now = LocalDateTime.now(clock);

        // 슬롯 행을 잠근 뒤 합계를 센다. 락 없이 "합계 → INSERT"를 하면 동시에 같은 합계를 읽고 정원을 넘긴다 (2주차 실험)
        TimeSlot slot = timeSlotRepository.findByIdForUpdate(slotId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "슬롯 " + slotId));
        Member member = memberRepository.findById(memberId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "회원 " + memberId));

        long used = reservationRepository.sumActivePartySize(slotId, now);
        if (used + partySize > slot.getCapacity()) {
            throw new BusinessException(ErrorCode.SLOT_FULL,
                    "slot=" + slotId + ", 정원=" + slot.getCapacity() + ", 사용=" + used + ", 요청=" + partySize);
        }

        return reservationRepository.save(Reservation.hold(member, slot, partySize, now)).getId();
    }
}

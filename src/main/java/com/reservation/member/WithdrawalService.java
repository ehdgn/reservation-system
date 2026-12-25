package com.reservation.member;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Clock;
import java.util.UUID;

import com.reservation.global.error.BusinessException;
import com.reservation.global.error.ErrorCode;
import com.reservation.notice.NoticeRepository;
import com.reservation.payment.PaymentRepository;
import com.reservation.reservation.ReservationRepository;
import com.reservation.slot.TimeSlotRepository;
import com.reservation.store.Store;
import com.reservation.store.StoreRepository;
import com.reservation.vacancy.VacancyWatchRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

// 회원 탈퇴. 회원 행을 지우지 않고 개인정보만 지운다: 지난 예약과 결제는 상대방(가게나 손님)의 기록이기도 해서 남아야 한다.
// 돈이나 약속이 남아 있으면 탈퇴를 막는다. 대신 취소해 주면 손님이 모르는 사이에 예약금 절반을 잃을 수 있다
@Slf4j
@Service
@RequiredArgsConstructor
public class WithdrawalService {

    private final MemberRepository memberRepository;
    private final StoreRepository storeRepository;
    private final TimeSlotRepository timeSlotRepository;
    private final ReservationRepository reservationRepository;
    private final PaymentRepository paymentRepository;
    private final NoticeRepository noticeRepository;
    private final VacancyWatchRepository vacancyWatchRepository;
    private final PasswordEncoder passwordEncoder;
    private final Clock clock;

    // READ_COMMITTED: 락을 기다린 뒤, 먼저 끝난 요청이 만든 예약을 볼 수 있어야 한다 (ReservationService.hold와 같은 이유)
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void withdraw(Long memberId, String password) {
        // hold도 회원 행을 잠그므로, 다른 화면에서 동시에 한 예약을 놓치지 않는다
        Member member = memberRepository.findByIdForUpdate(memberId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "회원 " + memberId));
        // 로그인된 화면을 잠깐 빌린 사람이 탈퇴시키지 못하게 한 번 더 확인한다
        if (!passwordEncoder.matches(password, member.getPasswordHash())) {
            throw new BusinessException(ErrorCode.PASSWORD_MISMATCH, "회원 " + memberId);
        }
        LocalDateTime now = LocalDateTime.now(clock);
        if (member.getRole() == Role.OWNER) {
            closeStores(memberId, now);
        } else if (reservationRepository.existsUpcomingByMember(memberId, now.toLocalDate(), now)) {
            throw new BusinessException(ErrorCode.UPCOMING_RESERVATION_EXISTS, "회원 " + memberId);
        } else if (paymentRepository.existsUnfinishedByMember(memberId)) {
            throw new BusinessException(ErrorCode.REFUND_IN_PROGRESS, "회원 " + memberId);
        }
        // 이메일은 겹치면 안 되므로 아무도 모르는 값으로 바꾼다. 원래 이메일로는 다시 가입할 수 있다. 비밀번호도 아무도 모르는 값
        member.withdraw("withdrawn-" + UUID.randomUUID() + "@deleted.invalid", passwordEncoder.encode(UUID.randomUUID().toString()));
        noticeRepository.deleteByMemberId(memberId);
        vacancyWatchRepository.deleteByMemberId(memberId);
        log.info("회원 탈퇴: {} {}", member.getRole(), memberId);
    }

    private void closeStores(Long ownerId, LocalDateTime now) {
        LocalDate today = now.toLocalDate();
        for (Store store : storeRepository.findByOwnerIdOrderByIdDesc(ownerId)) {
            // 예약은 시간대를 잠그고 하므로 여기서도 잠근다. 잠그지 않으면 "예약 없음"을 확인한 직후에 들어온 예약이 닫힌 가게에 남는다
            timeSlotRepository.lockFrom(store.getId(), today);
            if (reservationRepository.existsUpcomingByStore(store.getId(), today, now)) {
                throw new BusinessException(ErrorCode.UPCOMING_RESERVATION_EXISTS, "가게 " + store.getId());
            }
            store.closeForGood();
            storeRepository.removeLogo(store.getId()); // 사장님이 올린 것이라 남길 이유가 없다
        }
    }
}

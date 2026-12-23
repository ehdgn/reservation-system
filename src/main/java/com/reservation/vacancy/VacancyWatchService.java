package com.reservation.vacancy;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import com.reservation.global.error.BusinessException;
import com.reservation.global.error.ErrorCode;
import com.reservation.notice.NoticeService;
import com.reservation.reservation.ReservationRepository;
import com.reservation.slot.SlotService;
import com.reservation.slot.TimeSlot;
import com.reservation.slot.TimeSlotRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Slf4j
@Service
@RequiredArgsConstructor
public class VacancyWatchService {

    private final VacancyWatchRepository vacancyWatchRepository;
    private final TimeSlotRepository timeSlotRepository;
    private final ReservationRepository reservationRepository;
    private final SlotService slotService;
    private final NoticeService noticeService;
    private final TransactionTemplate transaction;
    private final Clock clock;

    // 지금 자리가 있는지는 확인하지 않는다. 신청하는 사이 자리가 났어도 5초 안에 알림이 간다
    @Transactional
    public void watch(Long memberId, Long slotId, int partySize) {
        LocalDateTime now = LocalDateTime.now(clock);
        TimeSlot slot = timeSlotRepository.findById(slotId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "슬롯 " + slotId));
        if (!now.isBefore(slot.startsAt())) {
            throw new BusinessException(ErrorCode.SLOT_CLOSED, "슬롯 시작 " + slot.startsAt());
        }
        int max = slot.getStore().getMaxPartySize();
        if (partySize > max) {
            throw new BusinessException(ErrorCode.PARTY_SIZE_EXCEEDED, "최대 " + max + "명, 요청 " + partySize + "명");
        }
        if (reservationRepository.existsActiveByMemberAndSlot(memberId, slotId, now)) {
            throw new BusinessException(ErrorCode.DUPLICATE_RESERVATION, "회원 " + memberId + ", 슬롯 " + slotId);
        }
        vacancyWatchRepository.save(slotId, memberId, partySize, now);
    }

    public void unwatch(Long memberId, Long slotId) {
        vacancyWatchRepository.delete(slotId, memberId);
    }

    public List<VacancyWatchResponse> mine(Long memberId) {
        LocalDateTime now = LocalDateTime.now(clock);
        return vacancyWatchRepository.findMine(memberId, now.toLocalDate(), now.toLocalTime()).stream()
                .map(VacancyWatchResponse::from).toList();
    }

    // 자리는 취소, 결제 시간 만료, 정원 늘리기, 휴무 취소로 난다. 만료는 시각이 지나면 저절로 일어나 끼어들 코드가 없다.
    // 그래서 일마다 알리지 않고 "신청이 있는 시간대에 지금 자리가 있나"를 한 곳에서 본다. 서버가 꺼졌다 켜져도 놓치지 않는다.
    // 자리 수보다 신청이 많아도 모두에게 알리고, 먼저 예약한 손님이 잡는다 (정원은 ReservationService.hold가 지킨다)
    @Scheduled(cron = "${schedule.vacancies}")
    public void notifyVacancies() {
        LocalDateTime now = LocalDateTime.now(clock);
        List<Long> watched = vacancyWatchRepository.findWatchedSlotIds(now.toLocalDate(), now.toLocalTime());
        if (watched.isEmpty()) return;

        slotService.bookableSeats(watched).forEach((slotId, seats) -> {
            int notified = 0;
            for (VacancyWatch watch : vacancyWatchRepository.findSatisfied(slotId, seats, now.toLocalDate(), now.toLocalTime())) {
                if (claim(watch, slotId, seats)) notified++;
            }
            if (notified > 0) log.info("빈자리 알림: 슬롯 {}, {}자리, {}명", slotId, seats, notified);
        });
    }

    // 신청 지우기와 알림 넣기를 묶어, 둘 중 하나만 되는 일을 막는다.
    // 한 명씩 커밋한다: 알림을 넣는 동안 시간대 행이 잠겨(외래키 확인), 한꺼번에 하면 알림을 받고 온 손님의 예약이 기다린다
    private boolean claim(VacancyWatch watch, Long slotId, int seats) {
        return Boolean.TRUE.equals(transaction.execute(tx -> {
            if (vacancyWatchRepository.claim(watch.getId(), seats) == 0) return false;
            noticeService.addVacancy(watch.getMember().getId(), slotId);
            return true;
        }));
    }

    // 지난 시간대의 신청이 쌓이면 5초마다 도는 조회가 점점 느려진다
    @Scheduled(cron = "${schedule.clean-vacancies}")
    public void deletePast() {
        vacancyWatchRepository.deletePast(LocalDate.now(clock));
    }
}

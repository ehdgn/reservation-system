package com.reservation.slot;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import com.reservation.global.error.BusinessException;
import com.reservation.global.error.ErrorCode;
import com.reservation.reservation.ReservationRepository;
import com.reservation.store.Store;
import com.reservation.store.StoreRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class SlotService {

    // 한 번에 너무 많이 만들지 않도록 (실수로 1년치를 요청하는 경우 등)
    private static final int MAX_DAYS_PER_REQUEST = 31;

    private final TimeSlotRepository timeSlotRepository;
    private final StoreRepository storeRepository;
    private final ReservationRepository reservationRepository;
    private final Clock clock;

    @Transactional
    public int createSlots(Long ownerId, Long storeId, CreateSlotsRequest request) {
        Store store = storeRepository.findById(storeId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "가게 " + storeId));
        // 리소스 소유자 확인: 사장님 역할이어도 남의 가게 슬롯은 만들 수 없다 (역할 확인은 보안 설정, 소유자 확인은 여기)
        if (!store.getOwner().getId().equals(ownerId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "가게 " + storeId + "의 사장님이 아닙니다");
        }

        LocalDate today = LocalDate.now(clock);
        if (request.from().isBefore(today)) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "오늘 이전 날짜에는 슬롯을 만들 수 없습니다");
        }
        if (request.to().isBefore(request.from())) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "종료 날짜가 시작 날짜보다 빠릅니다");
        }
        if (ChronoUnit.DAYS.between(request.from(), request.to()) >= MAX_DAYS_PER_REQUEST) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "한 번에 최대 " + MAX_DAYS_PER_REQUEST + "일까지 만들 수 있습니다");
        }

        // 이미 있는 슬롯은 건너뛴다 → 같은 요청을 두 번 보내도 중복이 생기지 않는다 (DB에도 UNIQUE 제약이 있음)
        Set<LocalDateTime> existing = timeSlotRepository.findByStoreIdAndSlotDateBetween(storeId, request.from(), request.to())
                .stream()
                .map(slot -> LocalDateTime.of(slot.getSlotDate(), slot.getStartTime()))
                .collect(Collectors.toSet());

        List<LocalTime> startTimes = store.slotStartTimes();
        List<TimeSlot> newSlots = new ArrayList<>();
        for (LocalDate date = request.from(); !date.isAfter(request.to()); date = date.plusDays(1)) {
            for (LocalTime start : startTimes) {
                if (!existing.contains(LocalDateTime.of(date, start))) {
                    newSlots.add(new TimeSlot(store, date, start, store.getDefaultCapacity()));
                }
            }
        }
        // shortcut: 같은 기간을 동시에 두 번 요청하면 UNIQUE 제약 위반이 500으로 나간다. 사장님 혼자 쓰는 기능이라 드묾. 문제가 되면 409로 변환
        timeSlotRepository.saveAll(newSlots);
        return newSlots.size();
    }

    @Transactional(readOnly = true)
    public List<SlotResponse> listByDate(Long storeId, LocalDate date) {
        if (!storeRepository.existsById(storeId)) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "가게 " + storeId);
        }
        List<TimeSlot> slots = timeSlotRepository.findByStoreIdAndSlotDateOrderByStartTime(storeId, date);
        if (slots.isEmpty()) {
            return List.of();
        }

        // 슬롯마다 합계 쿼리를 따로 보내면 슬롯 수만큼 쿼리가 나간다(N+1). 한 번의 GROUP BY 쿼리로 모든 슬롯의 사용 인원을 가져온다
        List<Long> slotIds = slots.stream().map(TimeSlot::getId).toList();
        Map<Long, Long> usedBySlot = reservationRepository.sumActivePartySizeBySlotIds(slotIds, LocalDateTime.now(clock))
                .stream()
                .collect(Collectors.toMap(ReservationRepository.SlotUsage::getSlotId, ReservationRepository.SlotUsage::getUsed));

        return slots.stream()
                .map(slot -> {
                    int used = usedBySlot.getOrDefault(slot.getId(), 0L).intValue();
                    // 정원을 줄인 직후 등으로 사용 인원이 정원보다 많아도 음수로 보여주지 않는다
                    int remaining = Math.max(0, slot.getCapacity() - used);
                    return new SlotResponse(slot.getId(), slot.getSlotDate(), slot.getStartTime(), slot.getCapacity(), remaining);
                })
                .toList();
    }
}

package com.reservation.slot;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import com.reservation.global.error.BusinessException;
import com.reservation.global.error.ErrorCode;
import com.reservation.reservation.ReservationRepository;
import com.reservation.store.Store;
import com.reservation.store.StoreRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class SlotService {

    // 한 번에 너무 많이 만들지 않도록 (실수로 1년치를 요청하는 경우 등). 이번 달 1일부터 다음 달 말일까지는 한 번에 만들 수 있다
    private static final int MAX_DAYS_PER_REQUEST = 62;
    // 예약은 다음 달 치까지만 열린다. 오픈 날이 1일이어도 한 달 전부터 준비할 수 있을 만큼만 둔다
    private static final int MAX_DAYS_AHEAD = 90;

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

        if (request.to().isAfter(today.plusDays(MAX_DAYS_AHEAD))) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "오늘부터 " + MAX_DAYS_AHEAD + "일 뒤까지만 만들 수 있습니다");
        }

        // 이미 있는 슬롯은 건너뛴다 → 같은 요청을 두 번 보내도 중복이 생기지 않는다 (DB에도 UNIQUE 제약이 있음)
        Set<LocalDateTime> existing = timeSlotRepository.findByStoreIdAndSlotDateBetween(storeId, request.from(), request.to())
                .stream()
                .map(slot -> LocalDateTime.of(slot.getSlotDate(), slot.getStartTime()))
                .collect(Collectors.toSet());

        List<LocalTime> startTimes = store.slotStartTimes();
        List<TimeSlot> newSlots = new ArrayList<>();
        for (LocalDate date = request.from(); !date.isAfter(request.to()); date = date.plusDays(1)) {
            if (store.isClosedOn(date)) continue;
            for (LocalTime start : startTimes) {
                if (!existing.contains(LocalDateTime.of(date, start))) {
                    newSlots.add(new TimeSlot(store, date, start, store.getDefaultCapacity()));
                }
            }
        }
        try {
            timeSlotRepository.saveAll(newSlots);
        } catch (DataIntegrityViolationException e) {
            // 같은 기간을 동시에 두 번 요청하면 위의 "이미 있는 슬롯" 확인을 둘 다 통과한다. 최종 방어선은 DB의 UNIQUE 제약 → 500 대신 409
            throw new BusinessException(ErrorCode.SLOT_ALREADY_EXISTS, "가게 " + storeId + ", " + request.from() + "~" + request.to());
        }
        return newSlots.size();
    }

    // 예약이 차지하는 시간대(시작 시각부터 이용 시간이 끝날 때까지)를 모두 잠근다. 첫 번째가 예약하는 시간대.
    // 두 예약의 이용 시간이 겹치면, 늦게 시작하는 쪽의 시간대를 둘 다 잠그게 되어 반드시 한 줄로 선다.
    // 항상 이른 시간부터 잠근다. 순서가 다르면 서로가 가진 시간대를 기다리는 데드락이 난다
    @Transactional(propagation = Propagation.MANDATORY) // 부른 쪽의 트랜잭션이 끝날 때까지 잠가야 의미가 있다
    public List<TimeSlot> lockStay(Long slotId) {
        TimeSlot slot = timeSlotRepository.findByIdForUpdate(slotId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "슬롯 " + slotId));
        List<TimeSlot> stay = new ArrayList<>(List.of(slot));
        stay.addAll(timeSlotRepository.findFollowingForUpdate(
                slot.getStore().getId(), slot.getSlotDate(), slot.getStartTime(), slot.lastSeatedMinute()));
        return stay;
    }

    // lockStay로 잠근 시간대에 지금 더 앉을 수 있는 인원
    @Transactional(propagation = Propagation.MANDATORY)
    public int remaining(List<TimeSlot> stay, LocalDateTime now) {
        TimeSlot slot = stay.getFirst();
        return remaining(slot, stay, reservationRepository.sumSeatedBetween(slot.getStore().getId(), slot.getSlotDate(),
                slot.earliestStillSeated(), slot.lastSeatedMinute(), now));
    }

    // 이용하는 동안 가장 붐비는 순간의 남은 자리. 인원은 누군가 새로 올 때만 늘어나므로 시간대의 시작 시각만 보면 된다.
    // 자리를 세는 곳은 여기뿐이다: 예약, 남은 자리 표시, 정원 변경, 빈자리 알림이 모두 이 계산을 쓴다
    private static int remaining(TimeSlot slot, List<TimeSlot> daySlots, List<ReservationRepository.SlotUsage> usages) {
        return daySlots.stream()
                .filter(s -> !s.getStartTime().isBefore(slot.getStartTime()) && !s.getStartTime().isAfter(slot.lastSeatedMinute()))
                .mapToInt(s -> s.getCapacity() - seatedAt(s, usages))
                .min().orElseThrow();
    }

    // 이 시간대가 시작할 때 앉아 있는 인원: 이 시간에 온 손님 + 앞 시간에 와서 아직 이용 중인 손님
    private static int seatedAt(TimeSlot slot, List<ReservationRepository.SlotUsage> usages) {
        return (int) usages.stream()
                .filter(u -> !u.getStartTime().isBefore(slot.earliestStillSeated()) && !u.getStartTime().isAfter(slot.getStartTime()))
                .mapToLong(ReservationRepository.SlotUsage::getUsed).sum();
    }

    // 이 시간대에 앉는 예약은 모두 lockStay로 이 행을 잠그므로 여기서는 한 행만 잠가도 된다.
    // 정원을 줄이면 초과 예약이 생길 수 있어 예약 생성과 같은 슬롯 락을 잡는다 (PLAN.md 4장 전이표: "정원을 줄이는 작업"은 락 필요).
    // 락이 없으면 "유효 인원 확인 → 정원 변경" 사이에 예약이 끼어들 수 있다
    @Transactional
    public SlotResponse changeCapacity(Long ownerId, Long storeId, Long slotId, int capacity) {
        LocalDateTime now = LocalDateTime.now(clock);
        TimeSlot slot = timeSlotRepository.findByIdForUpdate(slotId)
                .filter(s -> s.getStore().getId().equals(storeId))
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "가게 " + storeId + "의 슬롯 " + slotId));
        if (!slot.getStore().getOwner().getId().equals(ownerId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "가게 " + storeId + "의 사장님이 아닙니다");
        }

        int used = seatedAt(slot, reservationRepository.sumSeatedBetween(storeId, slot.getSlotDate(),
                slot.earliestStillSeated(), slot.getStartTime(), now));
        if (capacity < used) {
            throw new BusinessException(ErrorCode.CAPACITY_BELOW_RESERVED, "이 시간에 앉아 있을 손님 " + used + "명, 요청 정원 " + capacity);
        }
        slot.changeCapacity(capacity);
        return responses(timeSlotRepository.findByStoreIdAndSlotDateOrderByStartTime(storeId, slot.getSlotDate()), now).stream()
                .filter(s -> s.id().equals(slotId)).findFirst().orElseThrow();
    }

    // 슬롯 번호 → 지금 예약할 수 있는 자리 수. 꽉 찼거나, 쉬는 날이거나, 예약이 아직 열리지 않은 슬롯은 들어 있지 않다
    @Transactional(readOnly = true)
    public Map<Long, Integer> bookableSeats(List<Long> slotIds) {
        LocalDateTime now = LocalDateTime.now(clock);
        List<TimeSlot> sameDay = timeSlotRepository.findSameDayWithStore(slotIds);
        Map<Long, ReservationRepository.SlotUsage> usages = reservationRepository
                .sumSeatedBySlotIds(sameDay.stream().map(TimeSlot::getId).toList(), now).stream()
                .collect(Collectors.toMap(ReservationRepository.SlotUsage::getSlotId, usage -> usage));

        Set<Long> wanted = Set.copyOf(slotIds);
        Map<Long, Integer> seats = new HashMap<>();
        sameDay.stream().collect(Collectors.groupingBy(slot -> List.of(slot.getStore().getId(), slot.getSlotDate()))).values().forEach(day -> {
            List<ReservationRepository.SlotUsage> dayUsages = day.stream().map(slot -> usages.get(slot.getId())).filter(Objects::nonNull).toList();
            for (TimeSlot slot : day) {
                Store store = slot.getStore();
                if (!wanted.contains(slot.getId()) || !now.isBefore(slot.startsAt()) || store.isClosedOn(slot.getSlotDate())
                        || now.isBefore(store.bookingOpensAt(slot.getSlotDate()))) continue;
                int remaining = remaining(slot, day, dayUsages);
                if (remaining > 0) seats.put(slot.getId(), remaining);
            }
        });
        return seats;
    }

    @Transactional(readOnly = true)
    public List<SlotResponse> listByDate(Long storeId, LocalDate date) {
        // existsById 대신 읽어 둔다: 이용 시간을 알아야 하므로 어차피 필요하다
        storeRepository.findById(storeId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "가게 " + storeId));
        List<TimeSlot> slots = timeSlotRepository.findByStoreIdAndSlotDateOrderByStartTime(storeId, date);
        return slots.isEmpty() ? List.of() : responses(slots, LocalDateTime.now(clock));
    }

    // 하루치 슬롯 전체를 받는다. 슬롯마다 합계 쿼리를 보내면 N+1이 되므로 한 번의 GROUP BY 쿼리로 가져온다
    private List<SlotResponse> responses(List<TimeSlot> daySlots, LocalDateTime now) {
        List<ReservationRepository.SlotUsage> usages = reservationRepository
                .sumSeatedBySlotIds(daySlots.stream().map(TimeSlot::getId).toList(), now);
        return daySlots.stream()
                // 노쇼를 방문으로 고치면 정원을 넘을 수도 있다. 그래도 음수로 보여주지 않는다
                .map(slot -> new SlotResponse(slot.getId(), slot.getSlotDate(), slot.getStartTime(), slot.endTime(), slot.getCapacity(),
                        Math.max(0, remaining(slot, daySlots, usages))))
                .toList();
    }
}

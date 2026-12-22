package com.reservation.store;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;

import com.reservation.global.error.BusinessException;
import com.reservation.global.error.ErrorCode;
import com.reservation.member.MemberRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class StoreService {

    private final StoreRepository storeRepository;
    private final MemberRepository memberRepository;
    private final Clock clock;

    private static final int POPULAR_DAYS = 30;

    @Transactional
    public StoreResponse create(Long ownerId, CreateStoreRequest request) {
        if (!request.openTime().isBefore(request.closeTime())) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "영업 시작 시각은 종료 시각보다 빨라야 합니다");
        }
        Store store = Store.builder()
                // 사장님 역할은 보안 설정에서 이미 확인했다. 회원 행을 다시 읽지 않고 ID만 가진 참조로 연결한다
                .owner(memberRepository.getReferenceById(ownerId))
                .name(request.name())
                .address(request.address())
                .phone(request.phone())
                .openTime(request.openTime())
                .closeTime(request.closeTime())
                .slotIntervalMinutes(request.slotIntervalMinutes())
                .defaultCapacity(request.defaultCapacity())
                .maxPartySize(request.maxPartySize())
                .depositPerPerson(request.depositPerPerson())
                .bookingOpenDaysBefore(request.bookingOpenDaysBefore())
                .bookingOpenTime(request.bookingOpenTime())
                .closedDays(request.closedDays())
                .build();
        // 영업 시간은 나중에 바꿀 수 없으므로, 예약을 한 건도 받을 수 없는 설정은 등록할 때 막는다
        List<LocalTime> starts = store.slotStartTimes();
        if (starts.isEmpty()) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "예약 간격이 영업 시간보다 깁니다");
        }
        if (request.bookingOpenDaysBefore() == 0 && !request.bookingOpenTime().isBefore(starts.getLast())) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    "당일 예약만 받는 가게는 마지막 시간대(" + starts.getLast() + ")보다 일찍 예약을 열어야 합니다");
        }
        return StoreResponse.from(storeRepository.save(store));
    }

    @Transactional
    public StoreResponse update(Long ownerId, Long storeId, UpdateStoreRequest request) {
        Store store = storeRepository.findById(storeId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "가게 " + storeId));
        if (!store.getOwner().getId().equals(ownerId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "가게 " + storeId + "의 사장님이 아닙니다");
        }
        store.changeInfo(request.name(), request.address(), request.phone());
        if (request.closedDays() != null) store.changeClosedDays(request.closedDays());
        return StoreResponse.from(store);
    }

    // 응답 DTO로 바꾸는 일까지 트랜잭션 안에서 끝낸다 (open-in-view를 꺼서 트랜잭션 밖에서는 지연 로딩이 안 됨)
    @Transactional(readOnly = true)
    public StoreResponse get(Long storeId) {
        return storeRepository.findById(storeId)
                .map(StoreResponse::from)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "가게 " + storeId));
    }

    @Transactional(readOnly = true)
    public Page<StoreResponse> list(Pageable pageable) {
        return storeRepository.findAll(pageable).map(StoreResponse::from);
    }

    @Transactional(readOnly = true)
    public List<StoreResponse> popular(int count) {
        return storeRepository.findPopular(LocalDateTime.now(clock).minusDays(POPULAR_DAYS), Limit.of(count)).stream()
                .map(StoreResponse::from).toList();
    }

    @Transactional(readOnly = true)
    public List<StoreResponse> listByOwner(Long ownerId) {
        return storeRepository.findByOwnerIdOrderByIdDesc(ownerId).stream().map(StoreResponse::from).toList();
    }
}

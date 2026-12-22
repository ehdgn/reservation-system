package com.reservation.store;

import java.util.List;

import com.reservation.global.error.BusinessException;
import com.reservation.global.error.ErrorCode;
import com.reservation.member.MemberRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class StoreService {

    private final StoreRepository storeRepository;
    private final MemberRepository memberRepository;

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
                .build();
        return StoreResponse.from(storeRepository.save(store));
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
    public List<StoreResponse> listByOwner(Long ownerId) {
        return storeRepository.findByOwnerIdOrderByIdDesc(ownerId).stream().map(StoreResponse::from).toList();
    }
}

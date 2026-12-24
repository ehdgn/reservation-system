package com.reservation.store;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

import com.reservation.global.error.BusinessException;
import com.reservation.global.error.ErrorCode;
import com.reservation.member.MemberRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class StoreService {

    private final StoreRepository storeRepository;
    private final MemberRepository memberRepository;
    private final Clock clock;
    private final StringRedisTemplate redis;

    private static final int MAX_QUERY_LENGTH = 50;
    private static final int POPULAR_DAYS = 30;
    private static final String POPULAR_KEY = "store:popular";
    private static final Duration POPULAR_TTL = Duration.ofMinutes(5);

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
                .stayMinutes(request.stayMinutes())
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
            throw new BusinessException(ErrorCode.INVALID_INPUT, "이용 시간이 영업 시간보다 깁니다");
        }
        if (request.bookingOpenDaysBefore() == 0 && !request.bookingOpenTime().isBefore(starts.getLast())) {
            throw new BusinessException(ErrorCode.INVALID_INPUT,
                    "당일 예약만 받는 가게는 마지막 시간대(" + starts.getLast() + ")보다 일찍 예약을 열어야 합니다");
        }
        return StoreResponse.from(storeRepository.save(store));
    }

    @Transactional
    public StoreResponse update(Long ownerId, Long storeId, UpdateStoreRequest request) {
        Store store = getOwned(ownerId, storeId);
        store.changeInfo(request.name(), request.address(), request.phone());
        if (request.closedDays() != null) store.changeClosedDays(request.closedDays());
        return StoreResponse.from(store);
    }

    // 이미 받은 예약은 건드리지 않는다 (Store.changeClosedDays와 같은 이유)
    @Transactional
    public void addHoliday(Long ownerId, Long storeId, LocalDate date) {
        getOwned(ownerId, storeId);
        LocalDate today = LocalDate.now(clock);
        if (date.isBefore(today) || date.isAfter(today.plusYears(1))) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "쉬는 날은 오늘부터 1년 안에서 고를 수 있습니다");
        }
        storeRepository.addHoliday(storeId, date);
    }

    @Transactional
    public void removeHoliday(Long ownerId, Long storeId, LocalDate date) {
        getOwned(ownerId, storeId);
        storeRepository.removeHoliday(storeId, date);
    }

    private Store getOwned(Long ownerId, Long storeId) {
        Store store = storeRepository.findById(storeId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "가게 " + storeId));
        if (!store.getOwner().getId().equals(ownerId)) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "가게 " + storeId + "의 사장님이 아닙니다");
        }
        return store;
    }

    // 응답 DTO로 바꾸는 일까지 트랜잭션 안에서 끝낸다 (open-in-view를 꺼서 트랜잭션 밖에서는 지연 로딩이 안 됨)
    @Transactional(readOnly = true)
    public StoreResponse get(Long storeId) {
        return storeRepository.findById(storeId)
                .map(StoreResponse::from)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_FOUND, "가게 " + storeId));
    }

    @Transactional(readOnly = true)
    public Page<StoreResponse> list(String q, Pageable pageable) {
        // API와 화면이 함께 쓰므로 길이를 여기서 확인한다. 단어 수만큼 비교가 늘어나기 때문
        if (q.length() > MAX_QUERY_LENGTH) {
            throw new BusinessException(ErrorCode.INVALID_INPUT, "검색어는 " + MAX_QUERY_LENGTH + "자까지 쓸 수 있습니다");
        }
        List<String> words = Arrays.stream(q.split("\\s+")).filter(word -> !word.isEmpty()).toList();
        return storeRepository.findAll(StoreRepository.search(words), pageable).map(StoreResponse::from);
    }

    // 순위(가게 번호)만 5분 캐시한다. 예약마다 지우면 몰릴 때 캐시가 소용없어서, 시간이 지나면 저절로 지워지게 한다.
    // 이름·휴무일은 매번 DB에서 읽으므로 사장님이 고치면 바로 보인다
    // shortcut: 캐시가 막 지워진 순간의 요청들은 각자 다시 센다. 홈 방문이 아주 많아지면 스케줄러가 미리 채우게 바꾼다
    @Transactional(readOnly = true)
    public List<StoreResponse> popular(int count) {
        String cached = redis.opsForValue().get(POPULAR_KEY);
        List<Long> ids;
        if (cached == null) {
            ids = storeRepository.findPopularIds(LocalDateTime.now(clock).minusDays(POPULAR_DAYS), Limit.of(count));
            if (ids.isEmpty()) return List.of();
            redis.opsForValue().set(POPULAR_KEY, ids.stream().map(String::valueOf).collect(Collectors.joining(",")), POPULAR_TTL);
        } else {
            ids = Arrays.stream(cached.split(",")).map(Long::valueOf).toList();
        }
        return storeRepository.findAllById(ids).stream()
                .filter(Store::isListed) // 순위를 센 뒤에 사장님이 탈퇴한 가게
                .sorted(Comparator.comparingInt(store -> ids.indexOf(store.getId())))
                .map(StoreResponse::from).toList();
    }

    @Transactional(readOnly = true)
    public List<StoreResponse> listByOwner(Long ownerId) {
        return storeRepository.findByOwnerIdOrderByIdDesc(ownerId).stream().map(StoreResponse::from).toList();
    }
}

package com.reservation.store;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import jakarta.persistence.criteria.Predicate;

import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface StoreRepository extends JpaRepository<Store, Long>, JpaSpecificationExecutor<Store> {

    List<Store> findByOwnerIdOrderByIdDesc(Long ownerId);

    // 단어마다 이름이나 주소에 들어 있어야 한다. "종로 만두" → 종로에 있는 만둣집
    // 저장된 값의 띄어쓰기는 빼고 비교한다: "온기국수"로도 "온기 국수"를 찾는다
    // 글자 중간부터도 찾으므로 인덱스를 쓰지 못하고 모든 가게를 훑는다. 가게 1만 곳에서 잰 시간은 docs/load-test.md
    static Specification<Store> search(List<String> words) {
        return (store, query, cb) -> cb.and(Stream.concat(
                Stream.of(cb.isTrue(store.get("listed"))),
                words.stream().map(word -> {
                    // 손님이 넣은 %와 _가 "아무 글자"로 쓰이지 않게 한다
                    String pattern = "%" + word.replaceAll("[\\\\%_]", "\\\\$0") + "%";
                    return cb.or(Stream.of("name", "address").map(column -> cb.like(
                            cb.function("replace", String.class, store.get(column), cb.literal(" "), cb.literal("")),
                            pattern, '\\')).toArray(Predicate[]::new));
                })).toArray(Predicate[]::new));
    }

    // 최근 확정·방문한 예약이 많은 순. 같으면 새로 등록한 가게부터 (예약이 없는 가게도 빈자리를 채운다).
    // 결제하지 않았거나 취소한 예약은 세지 않는다: 돈을 내지 않고도 순위를 올릴 수 있기 때문
    // 가게마다 따로 세지 않고 한 번에 묶어 센다. 그래도 예약 20만 건에서 약 250ms라 StoreService가 결과를 캐시한다 (docs/load-test.md)
    @Query("""
            select s.id from Store s
            left join (select r.timeSlot.store.id as storeId, count(r) as teams from Reservation r
                       where r.createdAt >= :from
                         and r.status in (com.reservation.reservation.ReservationStatus.CONFIRMED,
                                          com.reservation.reservation.ReservationStatus.VISITED)
                       group by r.timeSlot.store.id) p on p.storeId = s.id
            where s.listed = true
            order by coalesce(p.teams, 0) desc, s.id desc
            """)
    List<Long> findPopularIds(@Param("from") LocalDateTime from, Limit limit);

    // 있던 로고를 지우고 새 번호로 넣는다. 한 문장이라 지우기만 하고 끝나는 일이 없다
    @Modifying(flushAutomatically = true)
    @Query(value = "REPLACE INTO store_logos (store_id, content) VALUES (:storeId, :content)", nativeQuery = true)
    void replaceLogo(@Param("storeId") Long storeId, @Param("content") byte[] content);

    @Modifying(flushAutomatically = true)
    @Query(value = "DELETE FROM store_logos WHERE store_id = :storeId", nativeQuery = true)
    void removeLogo(@Param("storeId") Long storeId);

    @Query(value = "SELECT content FROM store_logos WHERE store_id = :storeId AND id = :logoId", nativeQuery = true)
    Optional<byte[]> findLogo(@Param("storeId") Long storeId, @Param("logoId") Long logoId);

    // 이미 있는 날짜면 그대로 둔다. 동시에 두 번 눌러도 기본키 충돌로 실패하지 않는다
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "INSERT INTO store_holidays (store_id, holiday_date) VALUES (:storeId, :date) ON DUPLICATE KEY UPDATE store_id = store_id", nativeQuery = true)
    void addHoliday(@Param("storeId") Long storeId, @Param("date") LocalDate date);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "DELETE FROM store_holidays WHERE store_id = :storeId AND holiday_date = :date", nativeQuery = true)
    void removeHoliday(@Param("storeId") Long storeId, @Param("date") LocalDate date);
}

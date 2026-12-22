package com.reservation.global.web;

import java.util.List;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

// Spring Data의 Page를 그대로 JSON으로 내보내면 내부 구현이 응답 형식이 되어 버전업 때 바뀔 수 있다. 필요한 값만 고정된 모양으로
public record PageResponse<T>(List<T> content, int page, int size, long totalElements, int totalPages) {

    public static <T> PageResponse<T> from(Page<T> page) {
        return new PageResponse<>(page.getContent(), page.getNumber(), page.getSize(), page.getTotalElements(), page.getTotalPages());
    }

    // 정렬은 항상 최신순. 요청의 sort를 그대로 쓰면 ?sort=owner.phone처럼 응답에 없는 값의 순서가 새어 나간다.
    // 쪽 번호가 너무 크면 건너뛸 행 수가 int 범위를 넘어 500이 되므로 상한을 둔다 (결과는 빈 목록)
    public static Pageable newestFirst(int page, int size) {
        return PageRequest.of(Math.clamp(page, 0, Integer.MAX_VALUE / size - 1), size, Sort.by(Sort.Direction.DESC, "id"));
    }
}

package com.reservation.global.web;

import java.util.List;

import org.springframework.data.domain.Page;

// Spring Data의 Page를 그대로 JSON으로 내보내면 내부 구현이 응답 형식이 되어 버전업 때 바뀔 수 있다. 필요한 값만 고정된 모양으로
public record PageResponse<T>(List<T> content, int page, int size, long totalElements, int totalPages) {

    public static <T> PageResponse<T> from(Page<T> page) {
        return new PageResponse<>(page.getContent(), page.getNumber(), page.getSize(), page.getTotalElements(), page.getTotalPages());
    }
}

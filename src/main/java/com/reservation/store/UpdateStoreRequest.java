package com.reservation.store;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

// 언제 바꿔도 이미 받은 예약에 영향이 없는 정보만 받는다.
// 영업 시간·간격을 바꾸면 기존 시간대와 겹치고, 오픈 규칙을 바꾸면 이미 열린 날짜가 다시 닫힐 수 있다
public record UpdateStoreRequest(
        @NotBlank @Size(max = 100) String name,
        @NotBlank @Size(max = 255) String address,
        @NotBlank @Size(max = 20) String phone
) {
}

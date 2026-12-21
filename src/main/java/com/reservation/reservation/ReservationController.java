package com.reservation.reservation;

import java.net.URI;
import java.time.LocalDate;
import java.util.List;

import com.reservation.global.security.LoginMember;
import com.reservation.global.web.PageResponse;
import com.reservation.queue.QueueService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class ReservationController {

    private final ReservationService reservationService;
    private final QueueService queueService;

    // 손님만 (SecurityConfig). 입장권 확인은 예약 트랜잭션이 시작되기 전에 해야 한다 (이유는 requirePass 주석)
    @PostMapping("/api/v1/reservations")
    public ResponseEntity<ReservationResponse> create(@AuthenticationPrincipal LoginMember loginMember,
                                                      @Valid @RequestBody CreateReservationRequest request) {
        queueService.requirePass(loginMember.getId(), request.slotId());
        ReservationResponse response = reservationService.create(loginMember.getId(), request);
        return ResponseEntity.created(URI.create("/api/v1/reservations/" + response.id())).body(response);
    }

    @GetMapping("/api/v1/reservations/{reservationId}")
    public ReservationResponse get(@AuthenticationPrincipal LoginMember loginMember, @PathVariable Long reservationId) {
        return reservationService.get(loginMember.getId(), reservationId);
    }

    // 취소는 DELETE가 아니라 상태 변경: 노쇼 집계·환불 기록이 남아야 해서 지우지 않는다 (0주차 결정)
    @PatchMapping("/api/v1/reservations/{reservationId}")
    public ReservationResponse changeStatus(@AuthenticationPrincipal LoginMember loginMember,
                                            @PathVariable Long reservationId,
                                            @Valid @RequestBody ChangeStatusRequest request) {
        return reservationService.changeStatus(loginMember.getId(), reservationId, request.status());
    }

    @GetMapping("/api/v1/members/me/reservations")
    public PageResponse<ReservationResponse> myReservations(
            @AuthenticationPrincipal LoginMember loginMember,
            @PageableDefault(size = 20, sort = "id", direction = Sort.Direction.DESC) Pageable pageable) {
        return PageResponse.from(reservationService.myReservations(loginMember.getId(), pageable));
    }

    // 사장님만 (SecurityConfig), 그중에서도 해당 가게 사장님만 (서비스)
    @GetMapping("/api/v1/stores/{storeId}/reservations")
    public List<StoreReservationResponse> storeReservations(
            @AuthenticationPrincipal LoginMember loginMember,
            @PathVariable Long storeId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return reservationService.storeReservations(loginMember.getId(), storeId, date);
    }
}
